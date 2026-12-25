package cn.iocoder.yudao.module.kb.search;

import cn.iocoder.yudao.module.kb.dal.postgresql.KbSearchMapper;
import cn.iocoder.yudao.module.kb.dal.postgresql.KbSearchMapper.SearchRow;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.kb.attribute.KbAttributeService;
import cn.iocoder.yudao.module.kb.auth.KbAuthorization.Principal;
import cn.iocoder.yudao.module.kb.auth.KbIdentityService;
import cn.iocoder.yudao.module.kb.content.KbAttachmentText;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.DocumentType;
import cn.iocoder.yudao.module.kb.content.KbMarkdown;
import cn.iocoder.yudao.module.kb.content.KbPrivateFiles;
import cn.iocoder.yudao.module.kb.framework.KbStore;
import cn.iocoder.yudao.module.kb.node.KbNodeService;
import cn.iocoder.yudao.module.kb.node.KbNodeService.SearchScope;
import cn.iocoder.yudao.module.kb.node.KbNodeStore;
import cn.iocoder.yudao.module.kb.space.KbSpaceService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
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
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
@Slf4j
public class KbSearchService {

    private final KbSearchMapper mapper;
    private final TransactionTemplate transactions;
    private final KbSpaceService spaces;
    private final KbNodeService nodes;
    private final KbNodeStore nodeStore;
    private final KbDocumentStore documents;
    private final KbPrivateFiles files;
    private final KbAttributeService attributes;
    private final KbStore store;
    private final KbSearchIndex searchIndex;
    private final KbSearchSettings settings;
    private final KbIdentityService identity;

    public record Query(@Positive Long spaceId, @Size(max = 160) String keyword,
                        @Size(max = 64) String label, @Size(max = 64) String attributeCode,
                        @Size(max = 500) String attributeValue, @Size(max = 128) String reviewStatus,
                        @Min(1) @Max(100000) int pageNo, @Min(1) @Max(100) int pageSize,
                        @Size(max = 84) String documentCode, @Positive Long creatorUserId,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedFrom,
                        @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                        java.time.OffsetDateTime updatedTo, @Size(max = 9000) String attributeFilters,
                        @Positive Long folderId, @Size(max = 84) String exactNumber) {
        public Query(Long spaceId, String keyword, String label, String attributeCode, String attributeValue,
                     String reviewStatus, int pageNo, int pageSize) {
            this(spaceId, keyword, label, attributeCode, attributeValue, reviewStatus, pageNo, pageSize,
                    null, null, null, null, null, null, null);
        }
        public Query(Long spaceId, String keyword, String label, String attributeCode, String attributeValue,
                     String reviewStatus, int pageNo, int pageSize, String documentCode, Long creatorUserId,
                     java.time.OffsetDateTime updatedFrom, java.time.OffsetDateTime updatedTo, String attributeFilters) {
            this(spaceId, keyword, label, attributeCode, attributeValue, reviewStatus, pageNo, pageSize,
                    documentCode, creatorUserId, updatedFrom, updatedTo, attributeFilters, null, null);
        }

    }

    public record Child(long id, long spaceId, Long parentId, String type, String title, String number, Long versionNo) {}

    public record Children(List<Child> list, Long nextAfterId) {}

    /** 只读浏览按节点 ID 续查。权限先于分页，每次请求重新计算。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Children children(Principal actor, long spaceId, Long parentId, long afterId, int limit) {
        if (spaceId <= 0 || (parentId != null && parentId <= 0) || afterId < 0 || limit < 1 || limit > 100) {
            throw invalidParamException("请指定有效的知识库、上级节点和游标，每次最多读取 100 条");
        }
        SearchScope scope = nodes.searchScope(actor, spaceId);
        if (scope.spaces().isEmpty()) return new Children(List.of(), null);
        var rows = mapper.children(scope, parentId, afterId, limit + 1);
        if (rows.size() <= limit) return new Children(rows, null);
        return new Children(List.copyOf(rows.subList(0, limit)), rows.get(limit - 1).id());
    }

    public record Result(long id, long spaceId, String title, String number, String summary,
                         List<String> labels, String reviewStatus, String type, long creatorUserId,
                         java.time.OffsetDateTime updatedAt, Map<String, String> attributes, String creatorName,
                         List<String> highlightWords, long versionNo) {
    }

    public record Event(long id, long nodeId) {
    }

    private record CandidatePage(List<SearchRow> rows, long total) {
    }

    public PageResult<Result> search(Principal actor, Query query) {
        if (query.folderId() != null && query.spaceId() == null) return new PageResult<>(List.of(), 0L);
        SearchScope scope = nodes.searchScope(actor, query.spaceId());
        if (scope.spaces().isEmpty()) return new PageResult<>(List.of(), 0L);
        boolean fullText = settings.isFullTextEnabled();
        CandidatePage page;
        try {
            var recall = fullText ? searchIndex.recall(query.keyword(), scope.spaces(),
                    () -> mapper.outsideSubstring(scope, pattern(query.keyword()), KbSearchIndex.PAGE_BATCH + 1))
                    : KbSearchIndex.Recall.EMPTY;
            page = candidates(scope, query, fullText, recall.matches(), recall.broad() ? Mode.BROAD_PAGE : Mode.PAGE);
        } catch (org.springframework.dao.DataAccessException unavailable) {
            if (!fullText) throw unavailable;
            log.warn("知识库搜索投影不可用，使用标题、编号和文件名查询");
            page = candidates(scope, query, false, List.of(), Mode.PAGE);
        }
        return new PageResult<>(results(page.rows(), query, fullText), page.total());
    }

    /** 相关性检索只取首批所需的可读文档。每批都在数据库中核对版本、事件、权限和筛选条件。 */
    public List<Result> top(Principal actor, Query query) {
        return top(actor, query, false);
    }

    public List<Result> top(Principal actor, Query query, boolean metadataOnly) {
        if (query.pageNo() != 1 || query.pageSize() < 1 || query.pageSize() > 100) {
            throw invalidParamException("相关性检索仅支持第 1 页，每次 1 至 100 篇");
        }
        if (query.folderId() != null && query.spaceId() == null) return List.of();
        SearchScope scope = nodes.searchScope(actor, query.spaceId());
        if (scope.spaces().isEmpty()) return List.of();
        boolean fullText = !metadataOnly && settings.isFullTextEnabled();
        Map<Long, SearchRow> selected = new LinkedHashMap<>();
        try {
            if (fullText && query.keyword() != null && !query.keyword().isBlank()) {
                int batch = Math.max(32, query.pageSize() * 2);
                try (var cursor = searchIndex.ranked(query.keyword(), scope.spaces(), batch)) {
                    while (selected.size() < query.pageSize() && cursor.hasNext()) {
                        var hits = cursor.next();
                        if (hits.isEmpty()) continue;
                        var page = candidates(scope, query, true, hits, Mode.RANKED);
                        append(selected, page.rows(), query.pageSize());
                    }
                }
            }
            // 没有足够的分词结果时，补齐仅标题、编号、文件名或正文子串匹配的文档。
            if (selected.size() < query.pageSize()) {
                var page = candidates(scope, query, fullText, List.of(), Mode.LITERAL);
                append(selected, page.rows(), query.pageSize());
            }
        } catch (org.springframework.dao.DataAccessException unavailable) {
            if (!fullText) throw unavailable;
            log.warn("知识库相关性检索投影不可用，使用标题、编号和文件名查询");
            return results(candidates(scope, query, false, List.of(), Mode.LITERAL).rows(), query, false);
        }
        return results(List.copyOf(selected.values()), query, fullText);
    }

    private static void append(Map<Long, SearchRow> selected, List<SearchRow> rows, int limit) {
        for (var row : rows) {
            if (selected.size() == limit) break;
            selected.putIfAbsent(row.id(), row);
        }
    }

    private List<Result> results(List<SearchRow> rows, Query query, boolean fullText) {
        if (rows.isEmpty()) return List.of();
        List<String> words = rows.stream().anyMatch(SearchRow::wordMatch)
                ? searchIndex.analyzeWords(query.keyword()) : List.of();
        List<Result> page = new ArrayList<>();
        var ids = rows.stream().map(SearchRow::id).toList();
        var pageLabels = attributes.pageLabels(ids);
        var pageValues = attributes.pageValues(ids);
        var creatorNames = identity.displayNames(rows.stream().map(SearchRow::creatorUserId).distinct().toList());
        for (SearchRow candidate : rows) {
            List<String> highlightWords = candidate.wordMatch() ? words : List.of();
            var labels = pageLabels.getOrDefault(candidate.id(), List.of());
            var values = pageValues.getOrDefault(candidate.id(), Map.of());
            String body;
            if (!fullText) {
                body = "";
            } else if (DocumentType.FILE.name().equals(candidate.type())) {
                body = indexedAttachmentBody(candidate, labels, values);
            } else {
                body = candidate.indexedText() == null ? "" : KbMarkdown.text(candidate.indexedText());
            }
            page.add(new Result(candidate.id(), candidate.spaceId(), candidate.title(), candidate.number(),
                    excerpt(body, query.keyword(), highlightWords), labels, candidate.reviewStatus(), candidate.type(),
                    candidate.creatorUserId(), candidate.updatedAt(), values, creatorNames.get(candidate.creatorUserId()),
                    highlightWords, candidate.versionNo()));
        }
        return page;
    }

    public List<String> searchLabels(Principal actor, Long selectedSpace) {
        SearchScope scope = nodes.searchScope(actor, selectedSpace);
        return scope.spaces().isEmpty() ? List.of() : mapper.searchLabels(scope);
    }

    private enum Mode { PAGE, BROAD_PAGE, RANKED, LITERAL }

    private static String pattern(String keyword) {
        return "%" + keyword.strip().toLowerCase(Locale.ROOT)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private CandidatePage candidates(SearchScope scope, Query query, boolean indexed,
                                     List<KbSearchIndex.Match> indexMatches, Mode mode) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("scope", scope);
        if (query.folderId() != null) {
            params.put("folderId", query.folderId());
            params.put("folderSpace", query.spaceId());
        }
        if (query.documentCode() != null && !query.documentCode().isBlank()) {
            params.put("code", query.documentCode().strip());
        }
        if (query.exactNumber() != null) {
            if (query.exactNumber().isBlank()) throw invalidParamException("精确查询的文档编号不能为空");
            params.put("exactNumber", query.exactNumber().strip());
        }
        if (query.creatorUserId() != null) {
            params.put("creator", query.creatorUserId());
        }
        if (query.updatedFrom() != null) {
            params.put("updatedFrom", query.updatedFrom());
        }
        if (query.updatedTo() != null) {
            params.put("updatedTo", query.updatedTo());
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            params.put("keyword", pattern(query.keyword()));
            if (!indexMatches.isEmpty()) {
                params.put("hitIds", indexMatches.stream().map(KbSearchIndex.Match::id).toArray(Long[]::new));
                params.put("hitVersions", indexMatches.stream().map(KbSearchIndex.Match::version).toArray(Long[]::new));
                params.put("hitEvents", indexMatches.stream().map(KbSearchIndex.Match::eventId).toArray(Long[]::new));
            }
        }
        if (query.label() != null && !query.label().isBlank()) {
            params.put("label", query.label().strip());
        }
        List<AttributeFilter> filters = new ArrayList<>();
        for (var filter : attributeFilters(query).entrySet()) {
            String value = filter.getValue().strip();
            String text = "%" + value.toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            filters.add(new AttributeFilter(filter.getKey(), value, normalizedNumber(value), multiSelectQuery(value), text));
        }
        params.put("filters", filters);
        params.put("indexed", indexed);
        params.put("ranked", mode == Mode.RANKED);
        params.put("broad", mode == Mode.BROAD_PAGE);
        boolean paged = mode == Mode.PAGE || mode == Mode.BROAD_PAGE;
        params.put("paged", paged);
        if (query.reviewStatus() != null && !query.reviewStatus().isBlank()) {
            List<String> statuses = java.util.Arrays.stream(query.reviewStatus().split(","))
                    .map(String::strip).filter(status -> !status.isEmpty()).distinct().toList();
            if (!statuses.isEmpty()) {
                params.put("statuses", statuses);
            }
        }
        params.put("limit", query.pageSize());
        params.put("offset", (query.pageNo() - 1L) * query.pageSize());
        var rows = mapper.candidates(params);
        long total = rows.isEmpty() ? 0 : rows.get(0).matchCount();
        if (paged && rows.isEmpty() && query.pageNo() > 1) {
            total = mapper.countCandidates(params);
        }
        return new CandidatePage(rows, total);
    }

    public record AttributeFilter(String code, String value, String number, String multi, String text) {}

    private Map<String, String> attributeFilters(Query query) {
        Map<String, String> filters = new LinkedHashMap<>();
        if (query.attributeFilters() != null && !query.attributeFilters().isBlank()) {
            var parsed = JsonUtils.parseObjectQuietly(query.attributeFilters(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {});
            if (parsed == null) {
                throw invalidParamException("属性筛选格式无效");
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
            throw invalidParamException("属性筛选超出限制");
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

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void warmUpSearch() {
        if (settings.isFullTextEnabled()) {
            searchIndex.warmUp();
        }
    }

    @Scheduled(cron = "${yudao.kb.search-cron:-}", zone = "Asia/Shanghai")
    public void consume() {
        // 关闭时不消费事件，重新启用后继续更新索引。
        if (!settings.isFullTextEnabled()) return;
        transactions.executeWithoutResult(status -> {
            if (!Boolean.TRUE.equals(mapper.tryLock())) return;
            List<Event> events = mapper.pendingEvents();
            if (events.isEmpty() && !searchIndex.checkDue()) return;
            boolean indexEnabled = searchIndex.enabled();
            if (events.isEmpty() && !indexEnabled) return;
            long generation = mapper.activeGeneration();
            List<KbSearchIndex.Change> changes = new ArrayList<>();
            int failed = 0;
            String lastError = null;
            long failedEvent = 0;
            for (Event event : events) {
                Object savepoint = status.createSavepoint();
                try {
                    // 同一事件补发时直接复用已提交的正文。乱序到达的旧事件仍按当前版本重新生成。
                    var cached = mapper.indexedEntry(generation, event.nodeId(), event.id());
                    var entry = cached != null && cached.eventId() == event.id() ? cached
                            : project(generation, event.nodeId(),
                                    cached == null ? event.id() : Math.max(event.id(), cached.eventId()));
                    changes.add(new KbSearchIndex.Change(event.id(), event.nodeId(), entry));
                    status.releaseSavepoint(savepoint);
                } catch (RuntimeException failure) {
                    status.rollbackToSavepoint(savepoint);
                    status.releaseSavepoint(savepoint);
                    mapper.retryProjection(event.id());
                    failed++;
                    failedEvent = event.id();
                    lastError = failure.getClass().getSimpleName();
                }
            }
            if (failed > 0) {
                log.warn("知识库搜索投影本批失败 {} 条，最近事件 {}，类型 {}，已安排重试", failed, failedEvent, lastError);
            }
            Set<Long> delivered = indexEnabled
                    ? searchIndex.synchronize(changes, afterId -> indexPage(generation, afterId)) : Set.of();
            for (var change : changes) {
                if (!indexEnabled || delivered.contains(change.eventId())) {
                    mapper.finishEvent(change.eventId());
                } else {
                    mapper.retryIndex(change.eventId(), searchIndex.retrySeconds());
                }
            }
        });
    }

    private List<KbSearchIndex.Entry> indexPage(long generation, long afterId) {
        return mapper.indexPage(generation, afterId);
    }

    @Transactional(rollbackFor = Exception.class)
    public long rebuild(Principal actor) {
        if (!actor.platformAdmin()) throw exception(FORBIDDEN);
        requireFullText();
        mapper.lockGeneration();
        long previous = mapper.previousGeneration();
        long generation = mapper.createGeneration();
        List<Long> nodes = mapper.publishedIds();
        // A transaction may commit an already allocated event ID after this snapshot.
        // Snapshot rows start below any event so that pending events can always replay.
        for (long node : nodes) project(generation, node, 0);
        long projected = mapper.projectedCount(generation);
        if (projected != nodes.size()) throw new IllegalStateException("索引代次校验未通过");
        mapper.activateGeneration(generation);
        mapper.discardGenerations(generation, previous);
        store.audit(actor.userId(), null, null, "SEARCH_GENERATION_REBUILT");
        searchIndex.rebuild(afterId -> indexPage(generation, afterId));
        return projected;
    }

    @Transactional(rollbackFor = Exception.class)
    public int reindexSpace(Principal actor, long spaceId) {
        if (!spaces.get(actor, spaceId).canManage()) throw exception(FORBIDDEN);
        requireFullText();
        int count = mapper.reindexSpace(spaceId);
        store.audit(actor.userId(), null, spaceId, "SPACE_REINDEX_REQUESTED");
        return count;
    }

    private void requireFullText() {
        if (!settings.isFullTextEnabled()) {
            throw invalidParamException("知识库正文搜索未启用");
        }
    }

    private KbSearchIndex.Entry project(long generation, long id, long eventId) {
        var node = nodeStore.find(id);
        var document = documents.document(id);
        if (node == null || store.space(node.spaceId(), false) == null
                || node.recycledAt() != null || node.draft() || document == null
                || document.publishedAt() == null) {
            mapper.deleteEntry(generation, id, eventId);
            return null;
        }
        var version = documents.version(id, document.versionNo());
        String body = document.type() == DocumentType.FILE ? extracted(version.attachmentId())
                : KbMarkdown.text(version.body());
        String text = String.join("\n", node.title(), document.number() == null ? "" : document.number(), body,
                String.join(" ", attributes.labels(id)), String.join(" ", attributes.values(id).values()));
        String normalizedText = text.toLowerCase(Locale.ROOT);
        mapper.upsertEntry(generation, id, node.spaceId(), eventId, document.versionNo(), normalizedText);
        return new KbSearchIndex.Entry(id, node.spaceId(), document.versionNo(), eventId, normalizedText);
    }

    private String extracted(java.util.UUID id) {
        var file = id == null ? null : documents.attachment(id, false);
        return file == null ? "" : KbAttachmentText.forIndex(file, files.path(id));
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

    private String indexedAttachmentBody(SearchRow candidate, List<String> labels, Map<String, String> values) {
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
