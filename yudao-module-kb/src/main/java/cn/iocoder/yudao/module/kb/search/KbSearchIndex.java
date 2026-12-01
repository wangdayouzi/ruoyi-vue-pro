package cn.iocoder.yudao.module.kb.search;

import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.FieldValue;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Slf4j
@Component
public class KbSearchIndex {

    private final ObjectProvider<OpenSearchClient> clients;
    private final String index;
    private boolean initialized;
    private boolean needsBackfill;

    public KbSearchIndex(ObjectProvider<OpenSearchClient> clients,
                         @Value("${kb.search.index:kb-document-v1}") String index) {
        this.clients = clients;
        this.index = index;
    }

    public record Entry(long id, long spaceId, long version, long eventId, String text) {
    }

    public record Match(long id, long version, long eventId) {
    }

    public synchronized boolean initialize(java.util.function.Supplier<List<Entry>> currentEntries) {
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return false;
        if (initialized) return true;
        try {
            if (!client.indices().exists(request -> request.index(index)).value()) {
                needsBackfill = true;
                client.indices().create(request -> request.index(index)
                        .settings(settings -> settings.numberOfShards(1).numberOfReplicas(0))
                        .mappings(mapping -> mapping
                                .properties("search_text", property -> property.wildcard(value -> value.docValues(false)))
                                .properties("space_id", property -> property.long_(value -> value))
                                .properties("version", property -> property.long_(value -> value))
                                .properties("event_id", property -> property.long_(value -> value))));
            }
            if (needsBackfill) {
                for (Entry entry : currentEntries.get()) upsert(entry);
                needsBackfill = false;
            }
            initialized = true;
            return true;
        } catch (IOException | RuntimeException failure) {
            log.warn("知识库 OpenSearch 初始化失败，使用数据库搜索", failure);
            return false;
        }
    }

    public List<Match> search(String keyword, Set<Long> spaces) {
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null || keyword == null || keyword.isBlank()) return List.of();
        String pattern = "*" + keyword.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?") + "*";
        try {
            var spaceIds = spaces.stream().map(FieldValue::of).toList();
            var scope = org.opensearch.client.opensearch._types.query_dsl.Query.of(query ->
                    query.terms(terms -> terms.field("space_id").terms(values -> values.value(spaceIds))));
            var term = org.opensearch.client.opensearch._types.query_dsl.Query.of(query ->
                    query.wildcard(wildcard -> wildcard.field("search_text").value(pattern)));
            var response = client.search(request -> request.index(index).size(2000)
                    .source(source -> source.filter(filter -> filter.includes(List.of("version", "event_id"))))
                    .query(query -> query.bool(bool -> bool.filter(scope).must(term))),
                    com.fasterxml.jackson.databind.JsonNode.class);
            if (response.timedOut() || response.shards().failed() > 0) return List.of();
            return response.hits().hits().stream().filter(hit -> hit.source() != null && hit.source().has("event_id"))
                    .map(hit -> new Match(Long.parseLong(hit.id()), hit.source().path("version").asLong(),
                            hit.source().path("event_id").asLong())).toList();
        } catch (OpenSearchException failure) {
            if (failure.status() != 404) log.warn("知识库 OpenSearch 查询失败，状态 {}", failure.status());
        } catch (IOException | RuntimeException failure) {
            log.warn("知识库 OpenSearch 查询失败，使用数据库搜索", failure);
        }
        return List.of();
    }

    public void upsert(Entry entry) {
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return;
        try {
            client.index(request -> request.index(index).id(Long.toString(entry.id())).document(Map.of(
                    "space_id", entry.spaceId(), "version", entry.version(), "event_id", entry.eventId(), "search_text", entry.text())));
        } catch (IOException failure) {
            throw new IllegalStateException("知识库 OpenSearch 写入失败", failure);
        }
    }

    public void delete(long id) {
        OpenSearchClient client = clients.getIfAvailable();
        if (client == null) return;
        try {
            client.delete(request -> request.index(index).id(Long.toString(id)));
        } catch (OpenSearchException failure) {
            if (failure.status() != 404) throw failure;
        } catch (IOException failure) {
            throw new IllegalStateException("知识库 OpenSearch 删除失败", failure);
        }
    }
}
