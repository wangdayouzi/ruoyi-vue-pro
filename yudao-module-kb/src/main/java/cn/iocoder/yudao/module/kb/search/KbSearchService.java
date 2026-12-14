package cn.iocoder.yudao.module.kb.search;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import cn.iocoder.yudao.module.kb.content.KbMarkdown;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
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
    private final KbIdentityService identity;
    private final Tika tika = new Tika();

    public record Query(@Positive Long spaceId, @Size(max = 160) String keyword,
                        @Size(max = 64) String label, @Size(max = 64) String attributeCode,
                        @Size(max = 500) String attributeValue, @Size(max = 128) String reviewStatus,
                        @Min(1) @Max(100000) int pageNo, @Min(1) @Max(100) int pageSize,
                        @Size(max = 84) String documentCode, @Positive Long creatorUserId,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedFrom,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedTo, @Size(max = 9000) String attributeFilters,
                        @Positive Long folderId) {
        public Query(Long spaceId, String keyword, String label, String attributeCode, String attributeValue,
                     String reviewStatus, int pageNo, int pageSize) {
            this(spaceId, keyword, label, attributeCode, attributeValue, reviewStatus, pageNo, pageSize,
                    null, null, null, null, null, null);
        }
        public Query(Long spaceId, String keyword, String label, String attributeCode, String attributeValue,
                     String reviewStatus, int pageNo, int pageSize, String documentCode, Long creatorUserId,
                     java.time.OffsetDateTime updatedFrom, java.time.OffsetDateTime updatedTo, String attributeFilters) {
            this(spaceId, keyword, label, attributeCode, attributeValue, reviewStatus, pageNo, pageSize,
                    documentCode, creatorUserId, updatedFrom, updatedTo, attributeFilters, null);
        }

    }

    public record Result(long id, long spaceId, String title, String number, String summary,
                         List<String> labels, String reviewStatus, String type, long creatorUserId,
                         java.time.OffsetDateTime updatedAt, Map<String, String> attributes, String creatorName,
                         List<String> highlightWords) {
    }

    private record Event(long id, long nodeId) {
    }

    private record Candidate(long id, long spaceId, String title, String number, long versionNo, String reviewStatus,
                             String type, long creatorUserId, java.time.OffsetDateTime updatedAt, String indexedText) {
    }

    private record CandidatePage(List<Candidate> rows, long total) {
    }

    public PageResult<Result> search(Principal actor, Query query) {
        Map<Long, List<Long>> visibleIds = readableNodes(actor, query.spaceId());
        if (query.folderId() != null && query.spaceId() == null) return new PageResult<>(List.of(), 0L);
        if (visibleIds.isEmpty()) return new PageResult<>(List.of(), 0L);
        String visible = JsonUtils.toJsonString(visibleIds);
        Set<Long> visibleSpaces = visibleIds.keySet();
        List<KbSearchIndex.Match> indexMatches = searchIndex.search(query.keyword(), visibleSpaces);
        CandidatePage candidates;
        try {
            candidates = candidates(visibleSpaces, visible, query, true, indexMatches);
        } catch (org.springframework.dao.DataAccessException unavailable) {
            log.warn("知识库搜索投影不可用，使用标题、编号和文件名查询");
            candidates = candidates(visibleSpaces, visible, query, false, List.of());
            indexMatches = List.of();
        }
        Map<Long, Long> wordMatchVersions = new LinkedHashMap<>();
        indexMatches.stream().filter(KbSearchIndex.Match::wordMatch)
                .forEach(match -> wordMatchVersions.put(match.id(), match.version()));
        List<String> words = candidates.rows().stream().anyMatch(candidate -> isWordMatch(candidate, wordMatchVersions))
                ? searchIndex.analyzeWords(query.keyword()) : List.of();
        List<Result> page = new ArrayList<>();
        var creatorNames = identity.displayNames(candidates.rows().stream().map(Candidate::creatorUserId).distinct().toList());
        for (Candidate candidate : candidates.rows()) {
            List<String> highlightWords = isWordMatch(candidate, wordMatchVersions) ? words : List.of();
            var labels = attributes.labels(candidate.id());
            var values = attributes.values(candidate.id());
            String body;
            if (DocumentType.FILE.name().equals(candidate.type())) {
                body = indexedAttachmentBody(candidate, labels, values);
            } else {
                var version = documents.version(candidate.id(), candidate.versionNo());
                body = version == null ? "" : KbMarkdown.text(version.body());
            }
            page.add(new Result(candidate.id(), candidate.spaceId(), candidate.title(), candidate.number(),
                    excerpt(body, query.keyword(), highlightWords), labels, candidate.reviewStatus(), candidate.type(),
                    candidate.creatorUserId(), candidate.updatedAt(), values, creatorNames.get(candidate.creatorUserId()),
                    highlightWords));
        }
        return new PageResult<>(page, candidates.total());
    }

    public List<String> searchLabels(Principal actor, Long selectedSpace) {
        Map<Long, List<Long>> visible = readableNodes(actor, selectedSpace);
        if (visible.isEmpty()) return List.of();
        return jdbc.queryForList("""
                SELECT DISTINCT l.name
                FROM jsonb_each(CAST(? AS jsonb)) permitted(space_id, node_ids)
                CROSS JOIN LATERAL jsonb_array_elements_text(permitted.node_ids) AS ids(id)
                JOIN kb_node n ON n.id=CAST(ids.id AS bigint) AND n.space_id=CAST(permitted.space_id AS bigint)
                JOIN kb_document d ON d.node_id=n.id AND d.published_at IS NOT NULL
                JOIN kb_document_label dl ON dl.node_id=n.id
                JOIN kb_label l ON l.id=dl.label_id AND l.space_id=n.space_id
                WHERE n.recycled_at IS NULL AND NOT n.draft
                ORDER BY l.name
                """, String.class, JsonUtils.toJsonString(visible));
    }

    private Map<Long, List<Long>> readableNodes(Principal actor, Long selectedSpace) {
        Set<Long> spaceIds = spaces.readableSpaceIds(actor);
        if (selectedSpace != null) {
            if (!spaceIds.contains(selectedSpace)) return Map.of();
            spaceIds = Set.of(selectedSpace);
        }
        if (spaceIds.isEmpty()) return Map.of();
        Map<Long, List<Long>> visibleIds = new LinkedHashMap<>();
        for (long spaceId : spaceIds) {
            List<Long> ids = nodes.visibleDocumentIds(actor, spaceId);
            if (!ids.isEmpty()) {
                visibleIds.put(spaceId, ids);
            }
        }
        return visibleIds;
    }

    private CandidatePage candidates(Set<Long> spaces, String visible, Query query, boolean indexed,
                                     List<KbSearchIndex.Match> indexMatches) {
        String where = """
                FROM kb_node n JOIN kb_document d ON d.node_id=n.id
                JOIN kb_document_version v ON v.node_id=d.node_id AND v.version_no=d.version_no
                LEFT JOIN kb_attachment f ON f.id=v.attachment_id AND f.space_id=n.space_id
                    AND f.bound_node_id=n.id AND d.document_type='FILE'
                LEFT JOIN LATERAL (
                    SELECT result FROM kb_review_record WHERE node_id=n.id ORDER BY id DESC LIMIT 1
                ) r ON true
                WHERE n.space_id IN (:spaces) AND n.recycled_at IS NULL AND NOT n.draft
                  AND d.published_at IS NOT NULL
                  AND (n.space_id,n.id) IN (
                      SELECT CAST(visible.space_id AS bigint),CAST(ids.id AS bigint)
                      FROM jsonb_each(CAST(:visible AS jsonb)) visible(space_id, document_ids)
                      CROSS JOIN LATERAL jsonb_array_elements_text(visible.document_ids) ids(id)
                  )
                """;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("spaces", spaces);
        params.put("visible", visible);
        if (query.folderId() != null) {
            where += """
                     AND n.id IN (
                         WITH RECURSIVE subtree(id) AS (
                             SELECT id FROM kb_node
                             WHERE id=:folderId AND space_id=:folderSpace AND node_type='FOLDER'
                               AND recycled_at IS NULL AND NOT draft
                             UNION
                             SELECT child.id FROM kb_node child JOIN subtree parent ON child.parent_id=parent.id
                             WHERE child.space_id=:folderSpace AND child.recycled_at IS NULL AND NOT child.draft
                         )
                         SELECT id FROM subtree
                     )
                     """;
            params.put("folderId", query.folderId());
            params.put("folderSpace", query.spaceId());
        }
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
            where += " AND (lower(n.title) LIKE :keyword ESCAPE '!' OR lower(COALESCE(d.number,'')) LIKE :keyword ESCAPE '!'"
                    + " OR lower(COALESCE(f.filename,'')) LIKE :keyword ESCAPE '!'";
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
                params.put("indexMatches", JsonUtils.toJsonString(indexMatches));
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
            List<String> statuses = java.util.Arrays.stream(query.reviewStatus().split(","))
                    .map(String::strip).filter(status -> !status.isEmpty()).distinct().toList();
            if (!statuses.isEmpty()) {
                where += " AND COALESCE(r.result,'UNREVIEWED') IN (:statuses)";
                params.put("statuses", statuses);
            }
        }
        params.put("limit", query.pageSize());
        params.put("offset", (query.pageNo() - 1L) * query.pageSize());
        String indexedText = indexed ? """
                CASE WHEN d.document_type='FILE' THEN (SELECT e.searchable_text FROM kb_search_entry e
                    JOIN kb_search_alias a ON a.generation_id=e.generation_id AND a.name='active'
                    WHERE e.node_id=n.id AND e.space_id=n.space_id AND e.version_no=d.version_no) END
                """ : "NULL";
        String pageSql = "SELECT n.id,n.space_id,n.title,d.number,d.version_no,r.result,d.document_type,"
                + "n.created_by,v.edited_at," + indexedText + ",count(*) OVER() AS match_count " + where
                + " ORDER BY d.published_at DESC,n.id DESC LIMIT :limit OFFSET :offset";
        CandidatePage page = namedJdbc.query(pageSql, params, rows -> {
            List<Candidate> matches = new ArrayList<>();
            long total = 0;
            while (rows.next()) {
                total = rows.getLong("match_count");
                matches.add(new Candidate(rows.getLong(1), rows.getLong(2), rows.getString(3),
                        rows.getString(4), rows.getLong(5), rows.getString(6), rows.getString(7),
                        rows.getLong(8), rows.getObject(9, java.time.OffsetDateTime.class), rows.getString(10)));
            }
            return new CandidatePage(matches, total);
        });
        if (page.rows().isEmpty() && query.pageNo() > 1) {
            Long total = namedJdbc.queryForObject("SELECT count(*) " + where, params, Long.class);
            return new CandidatePage(List.of(), total == null ? 0 : total);
        }
        return page;
    }

    private Map<String, String> attributeFilters(Query query) {
        Map<String, String> filters = new LinkedHashMap<>();
        if (query.attributeFilters() != null && !query.attributeFilters().isBlank()) {
            var parsed = JsonUtils.parseObjectQuietly(query.attributeFilters(),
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
                ? JsonUtils.parseObjectQuietly(value,
                        new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {})
                : null;
        return JsonUtils.toJsonString(
                values == null || values.isEmpty() ? List.of(value) : values);
    }

    @Scheduled(cron = "${yudao.kb.search-cron:-}", zone = "Asia/Shanghai")
    public void consume() {
        transactions.executeWithoutResult(status -> {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT pg_try_advisory_xact_lock(hashtext('kb-search-generation'))
                    """, Boolean.class))) return;
            long generation = jdbc.queryForObject("SELECT generation_id FROM kb_search_alias WHERE name='active'", Long.class);
            boolean indexEnabled = searchIndex.enabled();
            boolean syncIndex = indexEnabled && searchIndex.initialize(afterId -> indexPage(generation, afterId));
            List<Event> events = jdbc.query("""
                    SELECT id,node_id FROM kb_search_event
                    WHERE delivered_at IS NULL AND dead_at IS NULL AND available_at<=CURRENT_TIMESTAMP
                    ORDER BY id LIMIT 40 FOR UPDATE SKIP LOCKED
                    """, (row, index) -> new Event(row.getLong(1), row.getLong(2)));
            List<KbSearchIndex.Change> changes = new ArrayList<>();
            for (Event event : events) {
                Object savepoint = status.createSavepoint();
                try {
                    Long indexedEvent = jdbc.queryForObject("""
                            SELECT MAX(event_id) FROM kb_search_entry WHERE generation_id=? AND node_id=?
                            """, Long.class, generation, event.nodeId());
                    var entry = project(generation, event.nodeId(),
                            indexedEvent == null ? event.id() : Math.max(event.id(), indexedEvent));
                    changes.add(new KbSearchIndex.Change(event.id(), event.nodeId(), entry));
                    status.releaseSavepoint(savepoint);
                } catch (RuntimeException failure) {
                    status.rollbackToSavepoint(savepoint);
                    status.releaseSavepoint(savepoint);
                    retrySearchEvent(event.id(), false);
                    log.warn("知识库搜索投影失败，事件 {}，类型 {}", event.id(), failure.getClass().getSimpleName());
                }
            }
            Set<Long> delivered = Set.of();
            if (syncIndex) {
                try {
                    delivered = searchIndex.sync(changes);
                } catch (RuntimeException failure) {
                    log.warn("知识库 OpenSearch 批量同步失败，保留待同步事件", failure);
                }
            }
            for (var change : changes) {
                if (!indexEnabled || delivered.contains(change.eventId())) {
                    jdbc.update("UPDATE kb_search_event SET delivered_at=CURRENT_TIMESTAMP WHERE id=?", change.eventId());
                } else {
                    retrySearchEvent(change.eventId(), true);
                }
            }
        });
    }

    private void retrySearchEvent(long eventId, boolean retryIndex) {
        jdbc.update("""
                UPDATE kb_search_event SET attempts=LEAST(attempts+1, 1000),
                  available_at=CURRENT_TIMESTAMP+
                    (LEAST(CASE WHEN ? THEN 60 ELSE 3600 END,5*(1 << LEAST(attempts,10)))*INTERVAL '1 second'),
                  dead_at=CASE WHEN NOT ? AND attempts>=7 THEN CURRENT_TIMESTAMP ELSE NULL END WHERE id=?
                """, retryIndex, retryIndex, eventId);
    }

    private List<KbSearchIndex.Entry> indexPage(long generation, long afterId) {
        return jdbc.query("""
                SELECT node_id,space_id,version_no,event_id,searchable_text
                FROM kb_search_entry WHERE generation_id=? AND node_id>? ORDER BY node_id LIMIT 100
                """, (row, index) -> new KbSearchIndex.Entry(row.getLong(1), row.getLong(2),
                row.getLong(3), row.getLong(4), row.getString(5)), generation, afterId);
    }

    @Transactional(rollbackFor = Exception.class)
    public long rebuild(Principal actor) {
        if (!actor.platformAdmin()) throw exception(FORBIDDEN);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext('kb-search-generation'))", (row, index) -> 0);
        long previous = jdbc.queryForObject("SELECT generation_id FROM kb_search_alias WHERE name='active'", Long.class);
        long generation = jdbc.queryForObject("INSERT INTO kb_search_generation DEFAULT VALUES RETURNING id", Long.class);
        List<Long> nodes = jdbc.queryForList("""
                SELECT n.id FROM kb_node n JOIN kb_document d ON d.node_id=n.id
                JOIN kb_space s ON s.id=n.space_id AND s.deleted_at IS NULL
                WHERE n.recycled_at IS NULL AND NOT n.draft AND d.published_at IS NOT NULL
                """, Long.class);
        // A transaction may commit an already allocated event ID after this snapshot.
        // Snapshot rows start below any event so that pending events can always replay.
        for (long node : nodes) project(generation, node, 0);
        long projected = jdbc.queryForObject("SELECT COUNT(*) FROM kb_search_entry WHERE generation_id=?", Long.class, generation);
        if (projected != nodes.size()) throw new IllegalStateException("索引代次校验未通过");
        jdbc.update("UPDATE kb_search_alias SET generation_id=? WHERE name='active'", generation);
        jdbc.update("DELETE FROM kb_search_generation WHERE id NOT IN (?,?)", generation, previous);
        store.audit(actor.userId(), null, null, "SEARCH_GENERATION_REBUILT");
        searchIndex.rebuild(afterId -> indexPage(generation, afterId));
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
        if (node == null || store.space(node.spaceId(), false) == null
                || node.recycledAt() != null || node.draft() || document == null
                || document.publishedAt() == null) {
            jdbc.update("DELETE FROM kb_search_entry WHERE generation_id=? AND node_id=? AND event_id<=?",
                    generation, id, eventId);
            return null;
        }
        var version = documents.version(id, document.versionNo());
        String body = document.type() == DocumentType.FILE ? extracted(version.attachmentId())
                : KbMarkdown.text(version.body());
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
        if (file == null || file.sizeBytes() > MAX_INDEXED_FILE_SIZE || KbPrivateFiles.isVideoMime(file.contentType())) return "";
        try (var input = TikaInputStream.get(files.path(id))) {
            Metadata metadata = new Metadata();
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, file.filename());
            return tika.parseToString(input, metadata, MAX_FILE_TEXT);
        } catch (Exception failure) {
            log.debug("知识库附件未提取正文，错误类型={}", failure.getClass().getSimpleName());
            return "";
        }
    }

    private boolean isWordMatch(Candidate candidate, Map<Long, Long> versions) {
        return Long.valueOf(candidate.versionNo()).equals(versions.get(candidate.id()));
    }

    private String excerpt(String body, String keyword, List<String> words) {
        String normalized = body.toLowerCase(Locale.ROOT);
        int location = keyword == null ? -1 : normalized.indexOf(keyword.strip().toLowerCase(Locale.ROOT));
        if (location < 0) {
            location = words.stream().mapToInt(word -> normalized.indexOf(word.toLowerCase(Locale.ROOT)))
                    .filter(index -> index >= 0).min().orElse(-1);
        }
        int start = Math.max(0, location - 45);
        return body.substring(start, Math.min(body.length(), start + 160));
    }

    private String indexedAttachmentBody(Candidate candidate, List<String> labels, Map<String, String> values) {
        String text = candidate.indexedText();
        if (text == null) return "";
        // Match the projection framing so stale metadata is never displayed as attachment body.
        String prefix = (candidate.title() + "\n" + java.util.Objects.toString(candidate.number(), "") + "\n")
                .toLowerCase(Locale.ROOT);
        String suffix = ("\n" + String.join(" ", labels) + "\n" + String.join(" ", values.values()))
                .toLowerCase(Locale.ROOT);
        int end = text.length() - suffix.length();
        return end >= prefix.length() && text.startsWith(prefix) && text.endsWith(suffix)
                ? text.substring(prefix.length(), end).strip() : "";
    }
}
