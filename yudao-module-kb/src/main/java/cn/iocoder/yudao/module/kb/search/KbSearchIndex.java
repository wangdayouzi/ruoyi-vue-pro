package cn.iocoder.yudao.module.kb.search;

import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.query_dsl.Operator;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.bulk.BulkOperation;
import org.opensearch.client.opensearch.core.search.Hit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;
import java.util.function.Supplier;

@Slf4j
@Component
public class KbSearchIndex {

    private final ObjectProvider<OpenSearchClient> clients;
    private final KbSearchHealth health = new KbSearchHealth(Clock.systemUTC());
    private final AtomicBoolean warmupStarted = new AtomicBoolean();
    private final String alias;
    private final String generationPrefix;

    public KbSearchIndex(ObjectProvider<OpenSearchClient> clients,
                         @Value("${kb.search.index:kb-document-v1}") String index) {
        this.clients = clients;
        this.alias = index + "-active";
        this.generationPrefix = index + "-gen-";
    }

    public record Entry(long id, long spaceId, long version, long eventId, String text) {
    }

    public record Match(long id, long version, long eventId) {
    }

    public record Change(long eventId, long nodeId, Entry entry) {
    }

    public boolean enabled() {
        return clients.getIfAvailable() != null;
    }

    /** 每个实例只预热一次。空查询不读取业务文档，也不创建滚动游标。 */
    void warmUp() {
        if (!warmupStarted.compareAndSet(false, true) || health.backingOff()) return;
        try {
            OpenSearchClient client = clients.getIfAvailable();
            if (client == null) return;
            client.search(request -> request.index(alias).size(0)
                    .query(query -> query.matchNone(none -> none)), Void.class);
            analyzeWords("预热");
        } catch (IOException | RuntimeException failure) {
            // 首次部署时别名可能尚未创建，不能因此让正常查询或索引同步进入退避。
            log.debug("知识库搜索预热已跳过，原因={}", reason(failure));
        }
    }

    int retrySeconds() {
        return health.retrySeconds();
    }

    boolean checkDue() {
        return health.checkDue(false);
    }

    Set<Long> synchronize(List<Change> changes, LongFunction<List<Entry>> page) {
        if (health.backingOff()) return Set.of();
        boolean check = health.checkDue(!changes.isEmpty());
        if (!check && changes.isEmpty()) return Set.of();
        try {
            OpenSearchClient client = clients.getIfAvailable();
            if (client == null) return Set.of();
            if (check && publishedGenerations(client).isEmpty()) rebuild(page);
            Set<Long> delivered = sync(client, changes);
            if (check) health.checked();
            return delivered;
        } catch (IOException | RuntimeException failure) {
            health.failed("索引同步", reason(failure));
            return Set.of();
        }
    }

    private static String reason(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        return cause.getClass().getSimpleName();
    }

    public void rebuild(LongFunction<List<Entry>> page) {
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return;
        String staging = generationPrefix + UUID.randomUUID();
        boolean publishing = false;
        try {
            var previous = publishedGenerations(client);
            client.indices().create(request -> request.index(staging)
                    .settings(settings -> settings.numberOfShards(1))
                    .mappings(mapping -> mapping
                            .properties("search_text", property -> property.wildcard(value ->
                                    value.docValues(false).copyTo("search_text_words")))
                            .properties("search_text_words", property -> property.text(value ->
                                    value.analyzer("icu_analyzer")))
                            .properties("space_id", property -> property.long_(value -> value))
                            .properties("version", property -> property.long_(value -> value))
                            .properties("event_id", property -> property.long_(value -> value))));
            long afterId = 0;
            while (true) {
                List<Entry> entries = page.apply(afterId);
                if (entries.isEmpty()) break;
                var operations = entries.stream().map(entry -> BulkOperation.of(operation ->
                        operation.index(item -> item.id(Long.toString(entry.id())).document(document(entry))))).toList();
                if (client.bulk(request -> request.index(staging).operations(operations)).errors()) {
                    throw new IllegalStateException("知识库重建索引批量写入失败");
                }
                afterId = entries.get(entries.size() - 1).id();
            }
            if (client.indices().refresh(request -> request.index(staging)).shards().failed() > 0) {
                throw new IllegalStateException("知识库重建索引刷新失败");
            }
            publishing = true;
            if (!client.indices().updateAliases(request -> {
                previous.forEach(name -> request.actions(action ->
                        action.remove(remove -> remove.index(name).alias(alias))));
                return request.actions(action -> action.add(add -> add.index(staging).alias(alias)));
            }).acknowledged()) {
                throw new IllegalStateException("知识库索引别名切换未确认");
            }
        } catch (IOException | RuntimeException failure) {
            if (!publishing) {
                try {
                    client.indices().delete(request -> request.index(staging));
                } catch (IOException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw new IllegalStateException("知识库 OpenSearch 重建失败", failure);
        }
    }

    private Set<String> publishedGenerations(OpenSearchClient client) throws IOException {
        try {
            return client.indices().getAlias(request -> request.index(generationPrefix + "*").name(alias))
                    .result().keySet();
        } catch (OpenSearchException failure) {
            if (failure.status() == 404) return Set.of();
            throw failure;
        }
    }

    static final int PAGE_BATCH = 2000;

    record Recall(List<Match> matches, boolean broad) {
        static final Recall EMPTY = new Recall(List.of(), false);
    }

    public List<Match> search(String keyword, Set<Long> spaces) {
        return recall(keyword, spaces, null).matches();
    }

    /**
     * 网页要求精确总数。如果首批已满，先检查数据库子串查询还缺哪些文档。
     * 缺口足够小时只向索引核对这些 ID。缺口较大仍继续滚动，不能截断分词结果。
     */
    Recall recall(String keyword, Set<Long> spaces, Supplier<List<Long>> remaining) {
        try (var cursor = new MatchCursor(keyword, spaces, PAGE_BATCH, false, List.of())) {
            List<Match> matches = new ArrayList<>();
            while (cursor.hasNext()) {
                var batch = cursor.next();
                if (cursor.failed) return Recall.EMPTY;
                if (remaining != null && matches.isEmpty() && cursor.hasNext()) {
                    var ids = remaining.get();
                    if (ids.size() <= PAGE_BATCH) {
                        if (ids.isEmpty()) return new Recall(List.of(), true);
                        try (var subset = new MatchCursor(keyword, spaces, PAGE_BATCH, false, ids)) {
                            return new Recall(subset.next(), true);
                        }
                    }
                }
                matches.addAll(batch);
            }
            return new Recall(matches, matches.size() >= PAGE_BATCH);
        }
    }

    MatchCursor ranked(String keyword, Set<Long> spaces, int size) {
        return new MatchCursor(keyword, spaces, size, true, List.of());
    }

    /** 每个游标只属于一次请求。只取命中标识，内容和可见性始终回库核对。 */
    final class MatchCursor implements AutoCloseable {
        private final OpenSearchClient client;
        private final Query query;
        private final int batch;
        private final boolean ranked;
        private final boolean subset;
        private String cursor;
        private boolean more;
        private boolean failed;

        private MatchCursor(String keyword, Set<Long> spaces, int batch, boolean ranked, List<Long> ids) {
            this.batch = batch;
            this.ranked = ranked;
            this.subset = !ids.isEmpty();
            client = keyword == null || keyword.isBlank() || spaces.isEmpty() || health.backingOff()
                    ? null : clients.getIfAvailable();
            more = client != null;
            if (!more) {
                query = null;
                return;
            }
            var spaceIds = spaces.stream().map(FieldValue::of).toList();
            var scope = Query.of(q -> q.terms(terms -> terms.field("space_id")
                    .terms(values -> values.value(spaceIds))));
            var words = Query.of(q -> q.match(match -> match.field("search_text_words")
                    .query(FieldValue.of(keyword.strip())).operator(Operator.And)));
            query = Query.of(q -> q.bool(bool -> {
                bool.filter(scope);
                if (subset) bool.filter(f -> f.ids(v -> v.values(ids.stream().map(String::valueOf).toList())));
                if (ranked) bool.must(words);
                else bool.filter(words);
                return bool;
            }));
        }

        boolean hasNext() {
            return more;
        }

        List<Match> next() {
            if (!more) return List.of();
            try {
                var response = cursor == null ? client.search(request -> {
                    if (!subset) request.scroll(time -> time.time("30s"));
                    if (!ranked) request.sort(sort -> sort.field(field -> field.field("_doc")));
                    return request.index(alias).size(batch).source(source -> source.fetch(false))
                            .docvalueFields(field -> field.field("version"))
                            .docvalueFields(field -> field.field("event_id")).query(query);
                }, Void.class) : client.scroll(r -> r.scrollId(cursor).scroll(time -> time.time("30s")), Void.class);
                if (response.scrollId() != null) cursor = response.scrollId();
                if (response.timedOut() || response.shards().failed() > 0) throw new IOException("索引响应不完整");
                var hits = response.hits().hits();
                more = !subset && hits.size() == batch;
                if (more && cursor == null) throw new IOException("缺少滚动游标");
                List<Match> matches = new ArrayList<>(hits.size());
                for (var hit : hits) {
                    if (hit.fields().containsKey("version") && hit.fields().containsKey("event_id")) {
                        matches.add(new Match(Long.parseLong(hit.id()), fieldValue(hit, "version"), fieldValue(hit, "event_id")));
                    }
                }
                return matches;
            } catch (IOException | RuntimeException failure) {
                more = false;
                failed = true;
                health.failed("查询", failure instanceof OpenSearchException e ? "HTTP " + e.status() : reason(failure));
                return List.of();
            }
        }

        @Override
        public void close() {
            if (cursor == null) return;
            try {
                client.clearScroll(r -> r.scrollId(cursor));
            } catch (IOException | RuntimeException failure) {
                log.debug("检索游标将自动过期", failure);
            }
        }
    }

    private static long fieldValue(Hit<?> hit, String name) {
        return hit.fields().get(name).toJson().asJsonArray().getJsonNumber(0).longValueExact();
    }

    public List<String> analyzeWords(String keyword) {
        if (keyword == null || keyword.isBlank() || health.backingOff()) return List.of();
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return List.of();
        try {
            return client.indices().analyze(request -> request.index(alias).field("search_text_words")
                            .text(keyword.strip())).tokens().stream().map(token -> token.token())
                    .filter(token -> !token.isBlank()).distinct().toList();
        } catch (IOException | RuntimeException failure) {
            log.debug("无法获取知识库搜索分词，使用整词高亮", failure);
            return List.of();
        }
    }

    private Set<Long> sync(OpenSearchClient client, List<Change> changes) throws IOException {
        if (changes.isEmpty()) return Set.of();
        List<BulkOperation> operations = new ArrayList<>();
        for (Change change : changes) {
            operations.add(change.entry() == null
                    ? BulkOperation.of(operation -> operation.delete(item -> item.id(Long.toString(change.nodeId()))))
                    : BulkOperation.of(operation -> operation.index(item ->
                            item.id(Long.toString(change.nodeId())).document(document(change.entry())))));
        }
        var result = client.bulk(request -> request.index(alias).requireAlias(true).operations(operations));
        if (result.items().size() != changes.size()) {
            throw new IllegalStateException("知识库 OpenSearch 批量同步响应条数不匹配");
        }
        Set<Long> delivered = new HashSet<>();
        String errorType = null;
        for (int i = 0; i < changes.size(); i++) {
            var item = result.items().get(i);
            if (item.error() == null) delivered.add(changes.get(i).eventId());
            else errorType = item.error().type();
        }
        if (errorType != null) health.rejected(changes.size() - delivered.size(), errorType);
        return delivered;
    }

    private Map<String, Object> document(Entry entry) {
        return Map.of("space_id", entry.spaceId(), "version", entry.version(),
                "event_id", entry.eventId(), "search_text", entry.text());
    }
}
