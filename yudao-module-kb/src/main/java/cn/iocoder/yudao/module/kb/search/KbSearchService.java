package cn.iocoder.yudao.module.kb.search;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Action;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.node.KbNodeStore.NodeType;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.metadata.Metadata;
import org.jsoup.Jsoup;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.FORBIDDEN;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@RequiredArgsConstructor
@Slf4j
public class KbSearchService {

    private static final int MAX_FILE_TEXT = 200_000;
    private static final long MAX_INDEXED_FILE_SIZE = 20L * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final TransactionTemplate transactions;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;
    private final KbNodeStore nodeStore;
    private final KbDocumentStore documents;
    private final KbPrivateFiles files;
    private final KbAttributeService attributes;
    private final KbStore store;
    private final KbSearchIndex searchIndex;
    private final Tika tika = new Tika();

    public record Query(@Positive Long spaceId, @Size(max = 160) String keyword,
                        @Size(max = 64) String label, @Size(max = 64) String attributeCode,
                        @Size(max = 500) String attributeValue, @Size(max = 16) String reviewStatus,
                        @Min(1) @Max(100000) int pageNo, @Min(1) @Max(100) int pageSize,
                        @Size(max = 80) String documentCode, @Positive Long creatorUserId,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedFrom,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedTo, @Size(max = 9000) String attributeFilters) {
        public Query(Long spaceId, String keyword, String label, String attributeCode, String attributeValue,
                     String reviewStatus, int pageNo, int pageSize) {
            this(spaceId, keyword, label, attributeCode, attributeValue, reviewStatus, pageNo, pageSize,
                    null, null, null, null, null);
        }
    }

    public record Result(long id, long spaceId, String title, String number, String summary,
                         List<String> labels, String reviewStatus, String type, long creatorUserId,
                         java.time.OffsetDateTime updatedAt, Map<String, String> attributes) {
    }

    private record Event(long id, long nodeId) {
    }

    private record Candidate(long id, long spaceId, String title, String number, long versionNo, String reviewStatus,
                             String type, long creatorUserId, java.time.OffsetDateTime updatedAt) {
    }

    public PageResult<Result> search(Principal actor, Query query) {
        Set<Long> spaceIds = spaces.readableSpaceIds(actor);
        if (query.spaceId() != null) {
            if (!spaceIds.contains(query.spaceId())) return new PageResult<>(List.of(), 0L);
            spaceIds = Set.of(query.spaceId());
        }
        if (spaceIds.isEmpty()) return new PageResult<>(List.of(), 0L);
        List<KbSearchIndex.Match> indexMatches = searchIndex.search(query.keyword(), spaceIds);
        List<Candidate> candidates;
        try {
            candidates = candidates(spaceIds, query, true, indexMatches);
        } catch (org.springframework.dao.DataAccessException unavailable) {
            log.warn("知识库搜索投影不可用，使用标题与编号查询");
            candidates = candidates(spaceIds, query, false, List.of());
        }
        Map<Long, Set<Long>> visible = new HashMap<>();
        List<Result> page = new ArrayList<>();
        long total = 0;
        int offset = (query.pageNo() - 1) * query.pageSize();
        for (Candidate candidate : candidates) {
            Set<Long> ids = visible.computeIfAbsent(candidate.spaceId(), space -> nodes.tree(actor, space).nodes().stream()
                    .filter(node -> node.type() == NodeType.DOCUMENT && node.actions().contains(Action.VIEW))
                    .map(KbNodeService.NodeView::id).collect(java.util.stream.Collectors.toSet()));
            if (!ids.contains(candidate.id())) continue;
            if (total >= offset && page.size() < query.pageSize()) {
                var version = documents.version(candidate.id(), candidate.versionNo());
                String body = version == null || version.body() == null ? "" : Jsoup.parse(version.body()).text();
                page.add(new Result(candidate.id(), candidate.spaceId(), candidate.title(), candidate.number(),
                        excerpt(body, query.keyword()), attributes.labels(candidate.id()), candidate.reviewStatus(),
                        candidate.type(), candidate.creatorUserId(), candidate.updatedAt(), attributes.values(candidate.id())));
            }
            total++;
        }
        return new PageResult<>(page, total);
    }

    private List<Candidate> candidates(Set<Long> spaces, Query query, boolean indexed, List<KbSearchIndex.Match> indexMatches) {
        String where = """
                SELECT n.id,n.space_id,n.title,d.number,d.version_no,r.result,d.document_type,n.created_by,v.edited_at
                FROM kb_node n JOIN kb_document d ON d.node_id=n.id
                JOIN kb_document_version v ON v.node_id=d.node_id AND v.version_no=d.version_no
                LEFT JOIN LATERAL (
                    SELECT result FROM kb_review_record WHERE node_id=n.id ORDER BY id DESC LIMIT 1
                ) r ON true
                WHERE n.space_id IN (:spaces) AND n.recycled_at IS NULL AND NOT n.draft
                  AND d.published_at IS NOT NULL
                """;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("spaces", spaces);
        if (query.documentCode() != null && !query.documentCode().isBlank()) {
            where += " AND strpos(lower(COALESCE(d.number,'')),lower(:code))>0";
            params.put("code", query.documentCode().strip());
        }
        if (query.creatorUserId() != null) {
            where += " AND n.created_by=:creator";
            params.put("creator", query.creatorUserId());
        }
        if (query.updatedFrom() != null) {
            where += " AND v.edited_at>=:updatedFrom";
            params.put("updatedFrom", query.updatedFrom());
        }
        if (query.updatedTo() != null) {
            where += " AND v.edited_at<=:updatedTo";
            params.put("updatedTo", query.updatedTo());
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            where += " AND (lower(n.title) LIKE :keyword ESCAPE '!' OR lower(COALESCE(d.number,'')) LIKE :keyword ESCAPE '!'";
            if (!indexMatches.isEmpty()) {
                where += """
                        OR EXISTS(SELECT 1
                            FROM jsonb_to_recordset(CAST(:indexMatches AS jsonb))
                                AS hits(id bigint, version bigint, "eventId" bigint)
                            JOIN kb_search_alias a ON a.name='active'
                            JOIN kb_search_entry e ON e.generation_id=a.generation_id
                                AND e.node_id=hits.id AND e.event_id=hits."eventId"
                            WHERE hits.id=n.id AND hits.version=d.version_no AND e.space_id=n.space_id)
                        """;
                params.put("indexMatches", cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(indexMatches));
            }
            if (indexed) {
                where += """
                        OR EXISTS(SELECT 1 FROM kb_search_entry e JOIN kb_search_alias a
                                  ON e.generation_id=a.generation_id AND a.name='active'
                                  WHERE e.node_id=n.id AND e.space_id=n.space_id AND e.version_no=d.version_no
                                    AND e.searchable_text LIKE :keyword ESCAPE '!')
                        """;
            }
            where += ")";
            params.put("keyword", "%" + query.keyword().strip().toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (query.label() != null && !query.label().isBlank()) {
            where += " " + """
                    AND EXISTS (SELECT 1 FROM kb_document_label dl JOIN kb_label l ON l.id=dl.label_id
                                WHERE dl.node_id=n.id AND l.space_id=n.space_id AND l.name=:label)
                    """;
            params.put("label", query.label().strip());
        }
        int filterIndex = 0;
        for (var filter : attributeFilters(query).entrySet()) {
            String code = "fieldCode" + filterIndex;
            String value = "fieldValue" + filterIndex++;
            String filterValue = filter.getValue().strip();
            where += """
                     AND EXISTS(SELECT 1 FROM kb_attribute_value av JOIN kb_attribute_definition ad ON ad.id=av.definition_id
                                WHERE av.node_id=n.id AND ad.space_id=n.space_id AND ad.enabled
                                  AND ad.code=:%s
                                  AND CASE ad.value_type
                                      WHEN 'MULTISELECT' THEN CAST(av.value AS jsonb) @> CAST(:%s AS jsonb)
                                      WHEN 'SELECT' THEN av.value=:%s
                                      WHEN 'DATE' THEN av.value=:%s
                                      WHEN 'NUMBER' THEN av.value=:%s
                                      WHEN 'USER' THEN av.value=:%s
                                      ELSE lower(av.value) LIKE :%s ESCAPE '!'
                                  END)
                    """.formatted(code, value + "Multi", value, value, value + "Number", value, value + "Text");
            params.put(code, filter.getKey());
            params.put(value, filterValue);
            params.put(value + "Number", normalizedNumber(filterValue));
            params.put(value + "Multi", multiSelectQuery(filterValue));
            params.put(value + "Text", "%" + filterValue.toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (query.reviewStatus() != null && !query.reviewStatus().isBlank()) {
            where += " AND COALESCE(r.result,'UNREVIEWED')=:status";
            params.put("status", query.reviewStatus());
        }
        return namedJdbc.query(where + " ORDER BY d.published_at DESC,n.id DESC", params,
                (row, index) -> new Candidate(row.getLong(1), row.getLong(2), row.getString(3),
                        row.getString(4), row.getLong(5), row.getString(6), row.getString(7),
                        row.getLong(8), row.getObject(9, java.time.OffsetDateTime.class)));
    }

    private Map<String, String> attributeFilters(Query query) {
        Map<String, String> filters = new LinkedHashMap<>();
        if (query.attributeFilters() != null && !query.attributeFilters().isBlank()) {
            var parsed = cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseObjectQuietly(query.attributeFilters(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {});
            if (parsed == null) {
                throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException("属性筛选格式无效");
            }
            filters.putAll(parsed);
        }
        if (query.attributeCode() != null && !query.attributeCode().isBlank()
                && query.attributeValue() != null && !query.attributeValue().isBlank()) {
            filters.put(query.attributeCode().strip(), query.attributeValue());
        }
        if (filters.size() > 16 || filters.entrySet().stream().anyMatch(entry ->
                entry.getKey().isBlank() || entry.getKey().length() > 64 || entry.getValue() == null
                        || entry.getValue().isBlank() || entry.getValue().length() > 500)) {
            throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException("属性筛选超出限制");
        }
        return filters;
    }

    private static String normalizedNumber(String value) {
        try {
            var number = new java.math.BigDecimal(value);
            return Math.abs((long) number.scale()) <= 50 ? number.stripTrailingZeros().toPlainString() : value;
        } catch (NumberFormatException invalid) {
            return value;
        }
    }

    private static String multiSelectQuery(String value) {
        var values = value.startsWith("[")
                ? cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseObjectQuietly(value,
                        new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {})
                : null;
        return cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(
                values == null || values.isEmpty() ? List.of(value) : values);
    }

    @Scheduled(cron = "${yudao.kb.search-cron:-}", zone = "Asia/Shanghai")
    public void consume() {
        transactions.executeWithoutResult(status -> {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT pg_try_advisory_xact_lock(hashtext('kb-search-generation'))
                    """, Boolean.class))) return;
            long generation = jdbc.queryForObject("SELECT generation_id FROM kb_search_alias WHERE name='active'", Long.class);
            boolean syncIndex = searchIndex.initialize(() -> jdbc.query("""
                    SELECT node_id,space_id,version_no,event_id,searchable_text FROM kb_search_entry WHERE generation_id=?
                    """, (row, index) -> new KbSearchIndex.Entry(row.getLong(1), row.getLong(2),
                    row.getLong(3), row.getLong(4), row.getString(5)), generation));
            List<Event> events = jdbc.query("""
                    SELECT id,node_id FROM kb_search_event
                    WHERE delivered_at IS NULL AND dead_at IS NULL AND available_at<=CURRENT_TIMESTAMP
                    ORDER BY id LIMIT 40 FOR UPDATE SKIP LOCKED
                    """, (row, index) -> new Event(row.getLong(1), row.getLong(2)));
            for (Event event : events) {
                Object savepoint = status.createSavepoint();
                boolean projected = false;
                try {
                    var entry = project(generation, event.nodeId(), event.id());
                    projected = true;
                    if (syncIndex) {
                        if (entry == null) searchIndex.delete(event.nodeId());
                        else searchIndex.upsert(entry);
                    }
                    jdbc.update("UPDATE kb_search_event SET delivered_at=CURRENT_TIMESTAMP WHERE id=?", event.id());
                    status.releaseSavepoint(savepoint);
                } catch (RuntimeException failure) {
                    if (!projected || failure instanceof org.springframework.dao.DataAccessException) {
                        status.rollbackToSavepoint(savepoint);
                    }
                    status.releaseSavepoint(savepoint);
                    jdbc.update("""
                            UPDATE kb_search_event SET attempts=attempts+1,
                              available_at=CURRENT_TIMESTAMP+(LEAST(3600,5*(1 << LEAST(attempts,10)))*INTERVAL '1 second'),
                              dead_at=CASE WHEN attempts>=7 THEN CURRENT_TIMESTAMP ELSE NULL END WHERE id=?
                            """, event.id());
                    log.warn("知识库搜索事件处理失败，事件 {}，类型 {}", event.id(), failure.getClass().getSimpleName());
                }
            }
        });
    }

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public long rebuild(Principal actor) {
        if (!actor.platformAdmin()) throw exception(FORBIDDEN);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext('kb-search-generation'))", (row, index) -> 0);
        long previous = jdbc.queryForObject("SELECT generation_id FROM kb_search_alias WHERE name='active'", Long.class);
        long generation = jdbc.queryForObject("INSERT INTO kb_search_generation DEFAULT VALUES RETURNING id", Long.class);
        List<Long> nodes = jdbc.queryForList("""
                SELECT n.id FROM kb_node n JOIN kb_document d ON d.node_id=n.id
                WHERE n.recycled_at IS NULL AND NOT n.draft AND d.published_at IS NOT NULL
                """, Long.class);
        // A transaction may commit an already allocated event ID after this snapshot.
        // Snapshot rows start below any event so that pending events can always replay.
        for (long node : nodes) project(generation, node, 0);
        long projected = jdbc.queryForObject("SELECT COUNT(*) FROM kb_search_entry WHERE generation_id=?", Long.class, generation);
        if (projected != nodes.size()) throw new IllegalStateException("索引代次校验未通过");
        jdbc.update("UPDATE kb_search_alias SET generation_id=? WHERE name='active'", generation);
        jdbc.update("DELETE FROM kb_search_generation WHERE id NOT IN (?,?)", generation, previous);
        jdbc.update("""
                INSERT INTO kb_search_event(node_id,operation)
                SELECT node_id,'UPSERT' FROM kb_search_entry WHERE generation_id=?
                """, generation);
        store.audit(actor.userId(), null, null, "SEARCH_GENERATION_REBUILT");
        return projected;
    }

    @Transactional(rollbackFor = Exception.class)
    public int reindexSpace(Principal actor, long spaceId) {
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
        int count = jdbc.update("""
                INSERT INTO kb_search_event(node_id,operation)
                SELECT node_id,'UPSERT' FROM kb_document WHERE space_id=? AND published_at IS NOT NULL
                """, spaceId);
        store.audit(actor.userId(), null, spaceId, "SPACE_REINDEX_REQUESTED");
        return count;
    }

    private KbSearchIndex.Entry project(long generation, long id, long eventId) {
        var node = nodeStore.find(id);
        var document = documents.document(id);
        if (node == null || node.recycledAt() != null || node.draft() || document == null
                || document.publishedAt() == null) {
            jdbc.update("DELETE FROM kb_search_entry WHERE generation_id=? AND node_id=? AND event_id<=?",
                    generation, id, eventId);
            return null;
        }
        var version = documents.version(id, document.versionNo());
        String body = version.body() == null ? extracted(version.attachmentId()) : Jsoup.parse(version.body()).text();
        String text = String.join("\n", node.title(), document.number() == null ? "" : document.number(), body,
                String.join(" ", attributes.labels(id)), String.join(" ", attributes.values(id).values()));
        String normalizedText = text.toLowerCase(Locale.ROOT);
        jdbc.update("""
                INSERT INTO kb_search_entry(generation_id,node_id,space_id,event_id,version_no,searchable_text)
                VALUES (?,?,?,?,?,?) ON CONFLICT (generation_id,node_id) DO UPDATE
                SET space_id=EXCLUDED.space_id,event_id=EXCLUDED.event_id,version_no=EXCLUDED.version_no,
                    searchable_text=EXCLUDED.searchable_text
                WHERE kb_search_entry.event_id<=EXCLUDED.event_id
                """, generation, id, node.spaceId(), eventId, document.versionNo(), normalizedText);
        return new KbSearchIndex.Entry(id, node.spaceId(), document.versionNo(), eventId, normalizedText);
    }

    private String extracted(java.util.UUID id) {
        var file = id == null ? null : documents.attachment(id, false);
        if (file == null || file.sizeBytes() > MAX_INDEXED_FILE_SIZE) return "";
        try (var input = Files.newInputStream(files.path(id))) {
            return tika.parseToString(input, new Metadata(), MAX_FILE_TEXT);
        } catch (Exception failure) {
            log.debug("知识库附件未提取正文，错误类型={}", failure.getClass().getSimpleName());
            return "";
        }
    }

    private String excerpt(String body, String keyword) {
        int location = keyword == null ? -1 : body.toLowerCase(Locale.ROOT).indexOf(keyword.strip().toLowerCase(Locale.ROOT));
        int start = Math.max(0, location - 45);
        return body.substring(start, Math.min(body.length(), start + 160));
    }
}
