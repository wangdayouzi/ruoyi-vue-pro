package cn.iocoder.yudao.module.kb.search;

import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch._types.query_dsl.Operator;
import org.opensearch.client.opensearch._types.query_dsl.Query;
import org.opensearch.client.opensearch.core.bulk.BulkOperation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;

@Slf4j
@Component
public class KbSearchIndex {

    private final ObjectProvider<OpenSearchClient> clients;
    private final KbSearchHealth health = new KbSearchHealth(Clock.systemUTC());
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

    public record Match(long id, long version, long eventId, boolean wordMatch) {
    }

    public record Change(long eventId, long nodeId, Entry entry) {
    }

    public boolean enabled() {
        return clients.getIfAvailable() != null;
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

    public List<Match> search(String keyword, Set<Long> spaces) {
        if (keyword == null || keyword.isBlank() || health.backingOff()) return List.of();
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return List.of();
        String pattern = "*" + keyword.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?") + "*";
        try {
            var spaceIds = spaces.stream().map(FieldValue::of).toList();
            var scope = org.opensearch.client.opensearch._types.query_dsl.Query.of(query ->
                    query.terms(terms -> terms.field("space_id").terms(values -> values.value(spaceIds))));
            var term = Query.of(query ->
                    query.wildcard(wildcard -> wildcard.field("search_text").value(pattern)));
            var words = Query.of(query -> query.match(match -> match.field("search_text_words")
                    .query(FieldValue.of(keyword.strip())).operator(Operator.And).queryName("kb_words")));
            var response = client.search(request -> request.index(alias).size(2000)
                    .source(source -> source.filter(filter -> filter.includes(List.of("version", "event_id"))))
                    .query(query -> query.bool(bool -> bool.filter(scope).should(term, words).minimumShouldMatch("1"))),
                    com.fasterxml.jackson.databind.JsonNode.class);
            if (response.timedOut() || response.shards().failed() > 0) return List.of();
            return response.hits().hits().stream().filter(hit -> hit.source() != null && hit.source().has("event_id"))
                    .map(hit -> new Match(Long.parseLong(hit.id()), hit.source().path("version").asLong(),
                            hit.source().path("event_id").asLong(), hit.matchedQueries().contains("kb_words"))).toList();
        } catch (OpenSearchException failure) {
            health.failed("查询", "HTTP " + failure.status());
        } catch (IOException | RuntimeException failure) {
            health.failed("查询", reason(failure));
        }
        return List.of();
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
