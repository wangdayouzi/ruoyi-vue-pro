package cn.iocoder.yudao.module.quality.service.statistics;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.util.MyBatisUtils;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.QualityArchiveReqVO;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryCriteria;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryCriteria.Area;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.QualityReportPath;
import com.baomidou.mybatisplus.core.metadata.IPage;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
public class QualityQuery {

    private static final Set<String> GROUPS = Set.of("PLATFORM_PROJECT", "PROJECT", "SD", "QC", "MONTH");
    private static final Set<String> REPLY_SCOPES = Set.of(
            "OPEN", "PENDING", "DEFERRING", "PAST_EXPECTED", "DEFERRED", "MISSING_DELAY");
    private static final Pattern FINDING_KEY = Pattern.compile("[0-9]+:[0-9]+");
    private static final List<String> REVIEW_ACTIONS = List.of(
            "update", "delete", "confirm", "revise", "history", "void", "download", "adjust-overdue");

    private final QualityAccess access;
    private final QualityQueryMapper mapper;

    public record ArchiveItem(long reviewId, long versionId, int versionNo, String reportNo,
                              List<String> directory, String filename) {}

    public record Manifest(List<ArchiveItem> items, int skipped, int incomplete) {}

    private QualityQueryCriteria criteria(QualityQueryReqVO filter, Area area) {
        String permission = switch (area) {
            case REVIEW -> "review";
            case REPLY -> "reply";
            case STATISTICS -> "statistics";
        };
        access.require(permission + ":query");
        String scope = filter.getReplyScope();
        if (scope != null && !scope.isBlank()) {
            check(REPLY_SCOPES.contains(scope), "请选择有效的报告回复范围");
            checkLegacyScope(filter, scope);
        }
        if (area == Area.STATISTICS) {
            LocalDate start = filter.getStartDate();
            LocalDate end = filter.getEndDate();
            check(start != null && end != null && !end.isBefore(start), "请选择统计起止日期");
        }
        // 回复列表始终以当前指派人为准，管理权限不扩大回复范围。
        boolean ownerOnly = area != Area.REPLY && !access.all(permission);
        return new QualityQueryCriteria(access.tenant(), access.actor(), area, ownerOnly, filter);
    }

    /** 先固定版本清单，用户实际选择目录后再按需下载。 */
    public Manifest archive(QualityArchiveReqVO filter) {
        access.require("review:archive");
        access.require("review:download");
        var query = criteria(filter, Area.REVIEW);
        List<Long> ids = filter.getReviewIds();
        if (ids != null) {
            check(!ids.isEmpty() && ids.stream().allMatch(id -> id != null && id > 0), "请勾选需要归档的报告");
        }
        var items = new ArrayList<ArchiveItem>();
        int skipped = 0;
        int incomplete = 0;
        for (var row : mapper.selectArchive(query, ids)) {
            if (row.replyStatus() == null) {
                skipped++;
                continue;
            }
            if (row.repliedCount() < row.findingCount() || row.missingDelayCount() > 0) {
                incomplete++;
            }
            var path = QualityReportPath.of(row.reportNo(), row.versionNo(), row.sentDate(), row.platformName());
            // 两地可在同一项目上发出相同的报告号，浏览器归档与服务端缓存都以租户作为第一层目录。
            var directory = new ArrayList<String>();
            directory.add(String.valueOf(query.getTenantId()));
            directory.addAll(path.directory());
            items.add(new ArchiveItem(row.reviewId(), row.versionId(), row.versionNo(), row.reportNo(),
                    List.copyOf(directory), path.filename()));
        }
        return new Manifest(items, skipped, incomplete);
    }

    private static PageResult<Map<String, Object>> pageResult(IPage<?> page, List<Map<String, Object>> records) {
        // 复制后再为前端添加权限和动作，避免改写 MyBatis 一级缓存中的行。
        List<Map<String, Object>> rows = new ArrayList<>(records.size());
        for (var row : records) {
            rows.add(new LinkedHashMap<>(row));
        }
        return new PageResult<>(rows, page.getTotal());
    }

    public PageResult<Map<String, Object>> replies(QualityQueryReqVO filter) {
        var query = criteria(filter, Area.REPLY);
        var page = MyBatisUtils.buildPage(filter);
        var rows = mapper.selectReplyPage(page, query);
        return new PageResult<>(rows, page.getTotal());
    }

    public PageResult<Map<String, Object>> reviews(QualityQueryReqVO filter) {
        var query = criteria(filter, Area.REVIEW);
        var page = MyBatisUtils.buildPage(filter);
        var result = pageResult(page, mapper.selectReportPage(page, query));
        if (result.getList().isEmpty()) {
            return result;
        }
        Set<String> permissions = new HashSet<>();
        for (String action : REVIEW_ACTIONS) {
            if (access.can("review:" + action)) {
                permissions.add(action);
            }
        }
        for (var row : result.getList()) {
            row.put("allowedActions", allowedActions(row, permissions, query));
        }
        return result;
    }

    private static Set<String> allowedActions(Map<String, Object> row, Set<String> permissions,
                                              QualityQueryCriteria query) {
        Set<String> actions = new HashSet<>(permissions);
        if ("VOID".equals(row.get("status"))) {
            actions.retainAll(Set.of("history"));
            return actions;
        }
        if ("DRAFT".equals(row.get("status"))) {
            actions.retainAll(Set.of("update", "delete", "confirm"));
            if (!Objects.equals(row.get("editorId"), query.getActorId())) {
                actions.removeAll(Set.of("update", "confirm"));
                if (query.isOwnerOnly()) {
                    actions.remove("delete");
                }
            }
            return actions;
        }
        actions.removeAll(Set.of("update", "delete"));
        boolean missingDelay = row.get("missingDelayCount") instanceof Number count && count.intValue() > 0;
        boolean remindResponders = Boolean.TRUE.equals(row.get("replyAssigned"))
                && (missingDelay || "待回复".equals(row.get("replyStatus")) || "部分回复".equals(row.get("replyStatus")));
        boolean notifySd = "无需回复".equals(row.get("replyStatus")) && row.get("sdUserId") != null;
        if (actions.contains("confirm") && (remindResponders || notifySd)) {
            actions.add("remind");
        }
        return actions;
    }

    public PageResult<Map<String, Object>> details(QualityQueryReqVO filter) {
        var query = criteria(filter, Area.STATISTICS);
        var page = MyBatisUtils.buildPage(filter);
        var result = pageResult(page, switch (Objects.toString(filter.getKind(), "")) {
            case "FINDING" -> {
                checkFindingSelection(filter);
                yield mapper.selectFindingPage(page, query);
            }
            case "REPORT", "WITH_FINDING" -> mapper.selectReportPage(page, query);
            case "PROJECT" -> mapper.selectProjectPage(page, query);
            default -> throw invalidParamException("无效明细类型");
        });
        boolean read = access.can("review:query");
        boolean all = read && access.all("review");
        for (var row : result.getList()) {
            Object owner = row.remove("ownerId");
            row.put("canOpen", read && (all || Objects.equals(owner, query.getActorId())));
            row.remove("draftId");
            row.remove("editorId");
            row.remove("lockVersion");
        }
        return result;
    }

    // 报告可以同时有多种待跟进事项。进入明细时只能进一步收窄，不能选中同报告的无关发现项。
    private static boolean withinScope(String scope, String type) {
        if (scope == null || scope.isBlank() || scope.equals(type)) return true;
        return switch (scope) {
            case "OPEN" -> "PENDING".equals(type) || "DEFERRING".equals(type) || "PAST_EXPECTED".equals(type);
            case "DEFERRED" -> "DEFERRING".equals(type) || "PAST_EXPECTED".equals(type);
            case "DEFERRING" -> "PAST_EXPECTED".equals(type);
            default -> false;
        };
    }

    private static void checkLegacyScope(QualityQueryReqVO filter, String scope) {
        check((!filter.isDeferred() || withinScope("DEFERRED", scope))
                        && (!filter.isMissingDelay() || "MISSING_DELAY".equals(scope))
                        && (filter.getOverdue() == null || (filter.getOverdue() && "PENDING".equals(scope))),
                "请勿同时指定不同的回复筛选条件");
    }

    private static void checkFindingSelection(QualityQueryReqVO filter) {
        String type = filter.findingScope();
        if (type != null) {
            check(REPLY_SCOPES.contains(type) || "ANSWERED".equals(type), "请选择有效的发现项回复范围");
            check(withinScope(filter.getReplyScope(), type), "发现项范围超出了报告跟进范围");
            checkLegacyScope(filter, type);
        }
        var keys = filter.getSelectedFindings();
        if (keys != null) {
            check(!keys.isEmpty() && keys.stream().allMatch(key -> key != null && FINDING_KEY.matcher(key).matches()),
                    "请重新勾选发现项");
        }
    }

    public record ExportData(QualityQueryReqVO filter, Set<String> sheets, Map<String, Object> summary,
                             List<Map<String, Object>> reports, List<Map<String, Object>> findings) {}

    /** 所有工作表共享一个只读快照，离开该事务后再执行耗时的 Excel 排版和压缩。 */
    public ExportData exportData(QualityQueryReqVO request) {
        access.require("statistics:export");
        var filter = new QualityQueryReqVO();
        BeanUtils.copyProperties(request, filter);
        filter.setIncludeTrend(false);
        boolean full = "FULL".equals(filter.getMode());
        check(full || "FINDINGS".equals(filter.getMode()), "无效的导出范围");
        if (full) {
            check(filter.getSelectedFindings() == null, "仅发现项明细支持勾选导出");
            check(filter.getOverdueType() == null || filter.getOverdueType().isBlank(),
                    "请从发现项明细按逾期范围导出");
            filter.setKeyword(null);
            filter.setFindingType(null);
        }
        Set<String> sheets = exportSheets(filter.getSheets(), full);
        var query = criteria(filter, Area.STATISTICS);
        List<Map<String, Object>> findings = List.of();
        List<Map<String, Object>> reports = List.of();
        if (sheets.contains("monthly") || sheets.contains("findings")) {
            checkFindingSelection(filter);
            findings = mapper.selectAllFindings(query);
            List<String> keys = filter.getSelectedFindings();
            check(keys == null || findings.size() == new HashSet<>(keys).size(), "所选记录已变化，请重新查询后勾选");
        }
        if (full && (sheets.contains("monthly") || sheets.contains("reports"))) {
            reports = mapper.selectAllReports(query);
        }
        Map<String, Object> summary = sheets.contains("summary") ? summary(query) : Map.of();
        return new ExportData(filter, sheets, summary, reports, findings);
    }

    private static Set<String> exportSheets(String requested, boolean full) {
        List<String> available = full ? List.of("monthly", "summary", "findings", "reports") : List.of("monthly", "findings");
        var selected = requested == null ? available : Arrays.asList(requested.split(",", -1));
        check(!selected.isEmpty() && available.containsAll(selected), "请选择有效的导出工作表");
        return new LinkedHashSet<>(selected);
    }

    public Map<String, Object> summary(QualityQueryReqVO filter) {
        return summary(criteria(filter, Area.STATISTICS));
    }

    private Map<String, Object> summary(QualityQueryCriteria query) {
        var filter = query.getFilter();
        check(filter.getGroupBy() != null && GROUPS.contains(filter.getGroupBy()), "无效分组");
        var groups = new ArrayList<Map<String, Object>>();
        Map<Object, List<Map<String, Object>>> children = new HashMap<>();
        Map<String, Map<String, Object>> byTime = new HashMap<>();
        Map<String, Object> totals = new LinkedHashMap<>();

        for (var source : mapper.selectSummary(query)) {
            var row = new LinkedHashMap<>(source);
            boolean rolledUp = ((Number) row.remove("rolled_up")).intValue() == 1;
            String period = (String) row.remove("period_key");
            Object project = row.remove("child_id");
            Object projectName = row.remove("child_label");
            if (period != null) {
                row.put("groupKey", period);
                row.put("label", period);
                byTime.put(period, row);
            } else if (rolledUp) {
                row.remove("groupKey");
                row.remove("label");
                totals = row;
            } else if (project != null) {
                Object platform = row.put("groupKey", project);
                row.put("platformCode", platform);
                row.put("label", projectName);
                children.computeIfAbsent(platform, k -> new ArrayList<>()).add(row);
            } else {
                groups.add(row);
            }
        }
        if ("PLATFORM_PROJECT".equals(filter.getGroupBy())) {
            for (var group : groups) {
                group.put("children", children.getOrDefault(group.get("groupKey"), List.of()));
            }
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("totals", totals);
        result.put("groups", groups);
        result.put("itemTotals", totals);
        if (filter.isIncludeTrend()) {
            result.put("trend", trend(filter, query.isDaily(), byTime));
        }
        return result;
    }

    private static List<Map<String, Object>> trend(QualityQueryReqVO filter, boolean daily,
                                                    Map<String, Map<String, Object>> byTime) {
        List<Map<String, Object>> trend = new ArrayList<>();
        LocalDate cursor = filter.getStartDate();
        while (!cursor.isAfter(filter.getEndDate())) {
            YearMonth month = YearMonth.from(cursor);
            String key = daily ? cursor.toString() : month.toString();
            var point = byTime.get(key);
            if (point == null) {
                point = new LinkedHashMap<>(Map.of("label", key, "dtsCount", 0, "reportFindingCount", 0, "otherCount", 0));
            }
            LocalDate end = daily ? cursor : month.atEndOfMonth();
            point.put("startDate", cursor.toString());
            point.put("endDate", (end.isAfter(filter.getEndDate()) ? filter.getEndDate() : end).toString());
            trend.add(point);
            cursor = end.plusDays(1);
        }
        return trend;
    }
}
