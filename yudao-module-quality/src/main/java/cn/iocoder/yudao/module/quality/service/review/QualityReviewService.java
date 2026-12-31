package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import cn.iocoder.yudao.module.quality.dal.dataobject.QualityReviewDO;
import cn.iocoder.yudao.module.quality.dal.dataobject.QualityVersionDO;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityEventMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityRequestMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityVersionMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.QualityReportFiles;
import cn.iocoder.yudao.module.quality.service.export.QualityTemplateService;
import cn.iocoder.yudao.module.system.api.dict.DictDataApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import com.fasterxml.jackson.annotation.JsonFormat;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.checkDocumentText;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.filled;
import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.NINGBO_TENANT_ID;
import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.SHANGHAI_TENANT_ID;

@Service
@RequiredArgsConstructor
public class QualityReviewService {

    private static final DateTimeFormatter REPLY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final QualityReviewMapper reviewMapper;
    private final QualityVersionMapper versionMapper;
    private final QualityRequestMapper requestMapper;
    private final QualityEventMapper eventMapper;
    private final QualityAccess access;
    private final QualityProjectService projects;
    private final AdminUserApi users;
    private final QualityProjectNumberService numbers;
    private final QualityReportFiles files;
    private final ApplicationEventPublisher events;
    private final DictDataApi dictionaries;
    private final QualityTemplateService templates;
    private final QualityResponderService responders;

    public List<Long> responderIds() {
        access.require("review:query");
        return responders.responderIds();
    }

    public record Review(long id, long owner, String baseId, String reportNo, String status,
                         Long current, int lockVersion) {}
    public record Version(long id, int number, Long previous, long editor, String status, String templateVersion, Snapshot snapshot,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate frozenOn) {
        public Version(long id, int number, Long previous, long editor, String status, String templateVersion, Snapshot snapshot) {
            this(id, number, previous, editor, status, templateVersion, snapshot, null);
        }
    }
    public record Detail(Review review, Version version) {
        public Map<UUID, Timing> getFindingTimings() {
            var form = version.snapshot().form();
            var today = version.frozenOn() != null ? version.frozenOn() : ReviewForm.today();
            Map<UUID, Timing> timings = new LinkedHashMap<>();
            if (version.number() > 0) {
                for (var row : form.findings()) timings.put(row.findingKey(), row.timing(form.dueDate(), today));
            }
            return timings;
        }
    }
    public record Platform(String value, String label) {}

    private static final List<Platform> DEFAULT_PLATFORMS = List.of(
            new Platform("IMMUNE", "免疫"), new Platform("GENE", "基因"), new Platform("FLOW", "流式"));
    private static final Map<Long, String> PLATFORM_DICTIONARIES = Map.of(
            SHANGHAI_TENANT_ID, "quality_platform_sh", NINGBO_TENANT_ID, "quality_platform_nb");

    public List<Platform> platformOptions() {
        if (!access.can("review:query")) {
            access.require("statistics:query");
        }
        String type = PLATFORM_DICTIONARIES.get(access.tenant());
        if (type == null) return DEFAULT_PLATFORMS;
        // 系统字典跨租户共享，字典类型只由访问租户决定。沿用字典排序，排除停用项。
        var options = dictionaries.getDictDataList(type).stream()
                .filter(item -> Objects.equals(item.getStatus(), 0) && filled(item.getValue()) && filled(item.getLabel()))
                .map(item -> new Platform(item.getValue(), item.getLabel()))
                .toList();
        check(!options.isEmpty(), "请先在字典管理中维护当前租户的 QC 统计平台：" + type);
        return options;
    }

    public Review read(long id, boolean lock) {
        access.require("review:query");
        Review report = lookup(id, lock);
        if (report.owner() != access.actor() && !access.all("review")) {
            throw new AccessDeniedException("报告不存在或无访问权限");
        }
        return report;
    }

    private Review lookup(long id, boolean lock) {
        var row = reviewMapper.selectReview(access.tenant(), id, lock);
        if (row == null) {
            throw new AccessDeniedException("报告不存在或无访问权限");
        }
        return new Review(row.getId(), row.getOwnerUserId(), row.getBaseId(), row.getReportNo(), row.getStatus(),
                row.getCurrentVersionId(), row.getLockVersion());
    }

    private Version load(long reviewId, Long versionId) {
        var row = versionMapper.selectVersion(access.tenant(), reviewId, versionId);
        if (row == null) {
            check(versionId == null, "版本不存在");
            return null;
        }
        return new Version(row.getId(), Objects.requireNonNullElse(row.getVersionNo(), 0), row.getPreviousVersionId(),
                row.getEditorUserId(), row.getStatus(), row.getTemplateVersion(), JsonUtils.parseObject(row.getData(), Snapshot.class), row.getFrozenOn());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(long id, Long versionId, Long draftId) {
        Review report = read(id, false);
        if ("DRAFT".equals(report.status())) {
            check(report.current() == null && versionId == null, "草稿尚未提交");
            Version draft = load(id, null);
            check(draft != null && (draftId == null || draftId == draft.id()), "草稿已变化");
            check(draft.editor() == access.actor(), "草稿仅编辑人可见");
            return new Detail(report, draft);
        }
        check(draftId == null && report.current() != null, "请刷新后查看正式报告");
        if (versionId != null || "VOID".equals(report.status())) {
            access.require("review:history");
        }
        return new Detail(report, load(id, versionId != null ? versionId : report.current()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ReviewDiff.Change> diff(long id, long versionId) {
        Version version = detail(id, versionId, null).version();
        Snapshot previous = version.previous() == null ? null : load(id, version.previous()).snapshot();
        return ReviewDiff.display(previous, version.snapshot());
    }

    public List<Map<String, Object>> history(long id, int pageNo, int pageSize, Long beforeId) {
        read(id, false);
        access.require("review:history");
        check(pageNo >= 1 && pageSize > 0 && pageSize <= 100 && (beforeId == null || beforeId > 0), "分页参数错误");
        // 下载会新增一条事件。向前翻页用游标，兼容只传页码的客户端。
        var page = new Page<>(beforeId == null ? pageNo : 1, pageSize, false);
        return eventMapper.selectHistory(page, access.tenant(), id, beforeId);
    }

    public Map<String, Object> options(String keyword, int pageNo, int pageSize, boolean includeDefaults) {
        boolean review = access.can("review:query");
        if (!review) {
            access.require("statistics:query");
        }
        var page = projects.search(keyword, pageNo, pageSize);
        List<Map<String, Object>> defaults = List.of();
        if (includeDefaults && review && !page.getList().isEmpty()) {
            defaults = reviewMapper.selectLastPlatforms(access.tenant(), page.getList());
        }
        return Map.of("list", page.getList(), "total", page.getTotal(), "defaults", defaults);
    }

    private String platform(String code) {
        return platformOptions().stream()
                .filter(option -> option.value().equals(code))
                .map(Platform::label).findFirst()
                .orElseThrow(() -> invalidParamException("请选择当前租户可用的统计平台"));
    }

    private static String name(AdminUserRespDTO user) {
        check(user != null && Objects.equals(user.getStatus(), 0), "人员不存在或已停用");
        check(filled(user.getNickname()), "请先维护人员姓名");
        checkDocumentText(user.getNickname(), "人员姓名");
        return user.getNickname();
    }

    private Snapshot snapshot(ReviewForm f, Snapshot previous) {
        check(f != null, "表单不能为空");
        f.validate(access.tenant() == SHANGHAI_TENANT_ID);
        // 项目号直接取表单文本，原有平台及人员名称沿用快照。
        ReviewForm old = previous == null ? null : previous.form();
        String label = old != null && old.platformCode().equals(f.platformCode())
                ? previous.platformName() : platform(f.platformCode());
        List<Long> assigned = f.hasFinding() ? f.response().userIds().stream().distinct().toList() : List.of();
        check(assigned.stream().allMatch(id -> id != null && id > 0), "请选择有效回复人");
        if (f.hasFinding()) responders.validate(assigned);
        boolean keepSd = old != null && old.sdUserId().equals(f.sdUserId());
        boolean keepQc = old != null && old.qcUserId().equals(f.qcUserId());
        Set<Long> ids = new LinkedHashSet<>(assigned);
        if (!keepSd) ids.add(f.sdUserId());
        if (!keepQc) ids.add(f.qcUserId());
        var people = users.getUserMap(ids);
        String names = String.join("、", assigned.stream().map(id -> name(people.get(id))).toList());
        check(names.length() <= 32767, "指定回复人姓名超过 Excel 单元格长度上限");
        var response = f.hasFinding() ? new Response(true, assigned, null, false, names, null, null, null) : null;
        return new Snapshot(f.withResponse(response), label,
                keepSd ? previous.sdName() : name(people.get(f.sdUserId())),
                keepQc ? previous.qcName() : name(people.get(f.qcUserId())));
    }

    @Transactional(rollbackFor = Exception.class)
    public Result write(String action, Command command) {
        access.require("review:query");
        if ("remind".equals(action)) access.require("review:confirm");
        check(command != null && command.requestId() != null, "缺少请求标识");
        var key = new QualityRequestMapper.Key(access.tenant(), access.actor(), action, command.requestId().toString());
        String digest = DigestUtils.md5DigestAsHex(JsonUtils.toJsonString(command).getBytes(StandardCharsets.UTF_8));
        if (requestMapper.claim(key, digest) == 0) {
            return previousResult(key, digest);
        }

        Result result;
        if ("save-draft".equals(action) && command.reviewId() == null) {
            access.require("review:create");
            check(command.draftId() == null && command.versionId() == null, "新建报告不能指定已有版本");
            Snapshot data = snapshot(command.form(), null);
            var report = new QualityReviewDO().setTenantId(key.tenantId()).setOwnerUserId(key.actor()).setBaseId(data.baseId());
            check(reviewMapper.insertDraft(report) == 1 && report.getId() != null, "新建报告失败");
            result = save(new Review(report.getId(), key.actor(), data.baseId(), null, "DRAFT", null, 0), null, data, "新建草稿");
        } else {
            check(command.reviewId() != null, "缺少报告 ID");
            Review report = read(command.reviewId(), true);
            check(Objects.equals(command.lockVersion(), report.lockVersion()), "记录已变化，请重新加载，当前输入尚未提交");
            check(!"VOID".equals(report.status()), "已作废报告只读");
            result = modify(action, command, report);
        }
        check(requestMapper.complete(key, JsonUtils.toJsonString(result)) == 1, "请求状态已变化，请刷新后重试");
        return result;
    }

    private Result previousResult(QualityRequestMapper.Key key, String digest) {
        var saved = requestMapper.selectReceipt(key);
        check(saved != null && digest.equals(saved.digest()), "请求标识已被使用");
        check(saved.result() != null, "请求处理中，请稍后再试");
        Result result = JsonUtils.parseObject(saved.result(), Result.class);
        if (result.reviewId() != null && !"discard-draft".equals(key.action())) {
            var current = read(result.reviewId(), false);
            // 重试不重复提交。顺延后旧回执关联的仍是同一份报告，展示其当前编号。
            if (result.reportNo() != null && !result.reportNo().equals(current.reportNo())) {
                return new Result(result.reviewId(), result.draftId(), result.lockVersion(), result.versionId(),
                        result.versionNo(), current.reportNo());
            }
        }
        return result;
    }

    private Result modify(String action, Command command, Review report) {
        return switch (action) {
            case "remind" -> remind(command, report);
            case "update-confirmed" -> updateConfirmed(command, report);
            case "void" -> voidReport(command, report);
            case "discard-draft", "save-draft", "confirm" -> editDraft(action, command, report);
            default -> throw invalidParamException("未知操作");
        };
    }

    private Result remind(Command command, Review report) {
        check("CONFIRMED".equals(report.status()) && report.current() != null
                && report.current().equals(command.versionId()), "请刷新后对当前生效报告发送提醒");
        Version version = load(report.id(), report.current());
        ReviewForm form = version.snapshot().form();
        check("EFFECTIVE".equals(version.status()), "请刷新后对当前生效报告发送提醒");
        // 收件人和邮件参数只取已锁定的生效版。补发不发布新版本。
        if (Boolean.FALSE.equals(form.hasFinding()) && form.findings().isEmpty()) {
            var sd = form.sdUserId() == null ? null : users.getUser(form.sdUserId());
            check(sd != null && CommonStatusEnum.isEnable(sd.getStatus()), "SD 已停用或不存在，请先更换专题负责人");
        } else {
            check(Boolean.TRUE.equals(form.hasFinding()) && form.findings().stream().anyMatch(f -> !f.answered()
                    || f.missingDelay(form.dueDate(), ReviewForm.today())),
                    "报告没有待回复或待补延期信息的发现项");
            Response assignment = form.response();
            check(assignment != null && assignment.required() && assignment.userIds() != null
                    && !assignment.userIds().isEmpty(), "报告未指定回复人");
            check(!responders.eligibleIds(assignment.userIds()).isEmpty(), "指定回复人均已停用或无回复权限，请先重新指定回复人");
        }
        requestNotice(report.id(), report.reportNo(), version.snapshot());
        access.log("邮件提醒", report.baseId(), report.id(), version.id(),
                form.hasFinding() ? "已提交对指定回复人的邮件提醒" : "已提交对 SD 的无发现项通知");
        return new Result(report.id(), null, report.lockVersion(), version.id(), version.number(), report.reportNo());
    }

    private Result updateConfirmed(Command command, Review report) {
        access.require("review:revise");
        access.require("review:confirm");
        check("CONFIRMED".equals(report.status()) && report.current() != null
                && report.current().equals(command.versionId()) && command.draftId() == null, "请刷新后修改当前版本");
        Version previous = load(report.id(), report.current());
        Snapshot data = snapshot(command.form(), previous.snapshot());
        check(Objects.equals(previous.snapshot().baseId(), data.baseId()), "项目编号不可变更");
        ReviewForm prior = previous.snapshot().form();
        if (QualityTemplateService.requiresDeadline(previous.templateVersion())) {
            check(filled(data.form().dueDate()), "请选择回复截止日期");
        }
        var revision = FindingReplies.retain(data.form(), prior);
        check(!ReviewDiff.compare(prior, revision.form()).isEmpty(), "内容未修改");
        Snapshot revised = data.withForm(revision.form());
        Result result = publish(report, null, previous, revised, command.reason());
        if (revision.needsNotice()) requestNotice(report.id(), result.reportNo(), revised);
        return result;
    }

    private Result voidReport(Command command, Review report) {
        access.require("review:void");
        check("CONFIRMED".equals(report.status()) && report.current() != null, "仅已提交的报告可作废");
        check(filled(command.reason()), "请填写作废原因");
        check(reviewMapper.voidReview(access.tenant(), report.id(), access.actor(), command.reason()) == 1, "报告状态已变化");
        access.log("作废", report.baseId(), report.id(), report.current(), command.reason());
        return new Result(report.id(), null, report.lockVersion() + 1, report.current(), null, report.reportNo());
    }

    private Result editDraft(String action, Command command, Review report) {
        check("DRAFT".equals(report.status()) && report.current() == null && command.versionId() == null,
                "仅未提交的报告可操作草稿");
        Version draft = load(report.id(), null);
        check(draft != null && Objects.equals(command.draftId(), draft.id()), "草稿已变化");
        if ("discard-draft".equals(action)) {
            access.require("review:delete");
            if (draft.editor() != access.actor()) {
                check(access.all("review") && filled(command.reason()), "代删除草稿须填写原因");
            }
            long tenantId = access.tenant();
            check(versionMapper.discardDraft(tenantId, report.id(), draft.id()) == 1, "草稿已变化");
            check(reviewMapper.discardDraft(tenantId, report.id()) == 1, "报告状态已变化");
            access.log("删除草稿", report.baseId(), report.id(), draft.id(), command.reason());
            return new Result(report.id(), null, report.lockVersion() + 1, null, null, null);
        }

        check(draft.editor() == access.actor(), "仅编辑本人可保存或提交草稿");
        if ("save-draft".equals(action)) {
            access.require("review:update");
            return save(report, draft, snapshot(command.form(), draft.snapshot()), "保存草稿");
        }
        access.require("review:confirm");
        Snapshot data = snapshot(draft.snapshot().form(), draft.snapshot());
        Result result = publish(report, draft, null, data, command.reason());
        requestNotice(report.id(), result.reportNo(), data);
        return result;
    }

    private QualityVersionDO versionRow(Review report, Version draft, Snapshot data) {
        ReviewForm form = data.form();
        var row = new QualityVersionDO().setTenantId(access.tenant()).setReviewId(report.id())
                .setPreviousVersionId(report.current()).setEditorUserId(access.actor())
                .setData(JsonUtils.toJsonString(data)).setReviewDate(LocalDate.parse(form.reviewDate()))
                .setSentDate(LocalDate.parse(form.sentDate())).setSdUserId(form.sdUserId()).setQcUserId(form.qcUserId());
        if (draft != null) {
            row.setId(draft.id()).setTemplateVersion(draft.templateVersion());
        }
        return row;
    }

    private Result save(Review report, Version draft, Snapshot data, String action) {
        var row = versionRow(report, draft, data);
        int written = draft == null ? versionMapper.insertDraft(row) : versionMapper.updateDraft(row);
        check(written == 1 && row.getId() != null, "草稿已变化");
        if (draft != null) {
            check(reviewMapper.updateProject(row.getTenantId(), report.id(), data.baseId()) == 1, "报告状态已变化");
        }
        access.log(action, data.baseId(), report.id(), row.getId(), null);
        return new Result(report.id(), row.getId(), report.lockVersion() + 1, report.current(), null, report.reportNo());
    }

    private void requestNotice(long reviewId, String number, Snapshot snapshot) {
        ReviewForm form = snapshot.form();
        if (form.hasFinding()) {
            events.publishEvent(new QualityReplyReminderEvent(access.tenant(), reviewId, form.baseId(), number,
                    form.dueDate(), form.findings().size(), form.response().userIds()));
        } else {
            events.publishEvent(new QualityNoFindingNoticeEvent(access.tenant(), reviewId, form.baseId(), number,
                    form.sdUserId(), snapshot.qcName(), form.reviewDate(), form.items()));
        }
    }

    private Result publish(Review report, Version draft, Version previous, Snapshot data, String reason) {
        check(Objects.equals(report.baseId(), data.baseId()), "报告项目号与版本内容不一致，请核对项目号");
        // 仅草稿首次提交取号。修订、回复和允许改为正常回复只更新版本，绝不重写已发编号。
        String number = previous == null ? numbers.issue(report.baseId()) : report.reportNo();
        var row = versionRow(report, draft, data);
        long tenantId = row.getTenantId();
        int versionNo = previous == null ? 1 : previous.number() + 1;
        if (previous != null) {
            check(versionMapper.supersede(tenantId, report.id(), previous.id()) == 1, "报告版本已变化");
        }
        // 首次提交时固定模板。后续补充回复和修订继续使用该报告的原版式。
        row.setVersionNo(versionNo).setReason(reason)
                .setTemplateVersion(previous == null ? templates.currentVersion() : previous.templateVersion());
        int written = draft == null ? versionMapper.insertPublished(row) : versionMapper.publishDraft(row);
        check(written == 1 && row.getId() != null && filled(row.getTemplateVersion()), "报告版本已变化");
        long versionId = row.getId();
        check(versionMapper.insertDetails(tenantId, versionId) == data.form().findings().size(),
                "发现项与审核内容关联不完整");
        check(reviewMapper.publish(tenantId, report.id(), previous == null ? number : null, versionId) == 1, "报告状态已变化");
        access.log(previous == null ? "确认" : "修改生效", report.baseId(), report.id(), versionId, reason);
        files.prepareAfterCommit(new QualityReportFiles.Source(tenantId, versionId, versionNo, number,
                row.getTemplateVersion(), data));
        return new Result(report.id(), null, report.lockVersion() + 1, versionId, versionNo, number);
    }

    private Detail assigned(long id, boolean lock) {
        access.require("reply:query");
        Review report = lookup(id, lock);
        if (!"CONFIRMED".equals(report.status()) || report.current() == null) {
            throw new AccessDeniedException("报告不可回复");
        }
        Version version = load(id, report.current());
        Response assignment = version.snapshot().form().response();
        if (assignment == null || !assignment.required() || assignment.userIds() == null
                || !assignment.userIds().contains(access.actor())) {
            throw new AccessDeniedException("仅指定回复人可访问");
        }
        return new Detail(report, version);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail replyDetail(long id) {
        return assigned(id, false);
    }

    @Transactional(rollbackFor = Exception.class)
    public Result answer(Answer command) {
        access.require("reply:submit");
        check(command != null, "请选择需要回复的报告");
        Detail detail = assigned(command.reviewId(), true);
        Review report = detail.review();
        check(command.lockVersion() == report.lockVersion(), "报告或回复已更新，请重新打开后核对");

        Snapshot before = detail.version().snapshot();
        long actor = access.actor();
        ReviewForm updated = FindingReplies.apply(before.form(), command.replies(), actor,
                name(users.getUser(actor)), LocalDateTime.now(ReviewForm.BUSINESS_ZONE).format(REPLY_TIME));
        String reason = FindingReplies.describe(before.form(), updated);
        return publish(report, null, detail.version(), before.withForm(updated), reason);
    }

    @Transactional(rollbackFor = Exception.class)
    public Result allowNormalReply(AllowNormalReply command) {
        access.require("review:adjust-overdue");
        check(command != null && command.findingKey() != null, "请选择发现项");
        Review report = read(command.reviewId(), true);
        check("CONFIRMED".equals(report.status()) && report.current() != null, "仅已确认的报告可使用「允许改为正常回复」");
        check(Objects.equals(command.lockVersion(), report.lockVersion()), "报告或回复已更新，请重新打开后核对");
        Version current = load(report.id(), report.current());
        var form = current.snapshot().form();
        var rows = new ArrayList<>(form.findings());
        for (int i = 0; i < rows.size(); i++) {
            Finding old = rows.get(i);
            if (!old.findingKey().equals(command.findingKey())) continue;
            Finding adjusted = FindingReplies.allowNormalReply(old, form.dueDate(), ReviewForm.today(), command.reason());
            rows.set(i, adjusted);
            String reason = "发现项 " + (i + 1) + " 允许改为正常回复，" + adjusted.adjustmentReason();
            return publish(report, null, current, current.snapshot().withForm(form.withFindings(rows)), reason);
        }
        throw invalidParamException("发现项已变化，请重新打开报告");
    }
}
