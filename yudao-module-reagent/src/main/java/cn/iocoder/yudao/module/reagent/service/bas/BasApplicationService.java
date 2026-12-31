package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationChangeDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationChangeMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasCounterMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.ProjectMethodRequestMapper;
import cn.iocoder.yudao.module.system.api.notify.NotifyMessageSendApi;
import cn.iocoder.yudao.module.system.api.notify.dto.NotifySendSingleToUserReqDTO;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.ZoneId;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.*;
import static cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodUsers.checkTenant;

@Service
@Validated
@RequiredArgsConstructor
public class BasApplicationService {
    private static final ZoneId TIME_ZONE = ZoneId.of("Asia/Shanghai");
    private final OfficeConverter converter;
    private final BasApplicationMapper applications;
    private final BasApplicationChangeMapper changes;
    private final BasCounterMapper counters;
    private final ProjectMethodRequestMapper requests;
    private final ProjectMethodUsers users;
    private final NotifyMessageSendApi notifications;
    private final ApplicationEventPublisher events;
    private final BasDesignationTemplateService templates;

    public BasApplicationOptionsRespVO options(long tenant) {
        return BasTenantRules.forTenant(tenant).options(BasDesignationTemplateService.requiresSponsor(tenant));
    }

    @Transactional(rollbackFor = Exception.class)
    public BasApplicationRespVO submit(long tenant, long applicant, UUID requestId,
                                       @Valid BasApplicationDetailsVO details) {
        checkTenant(tenant);
        validateSponsorNumber(tenant, details);
        requests.lockRequest("bas:" + requestId);
        BasApplicationDO existing = applications.selectApplication(tenant, requestId.toString());
        if (existing != null) {
            if (!Long.valueOf(applicant).equals(existing.getApplicantId())) {
                throw exception(PROJECT_METHOD_CONFLICT, "此提交标识已被使用，请重新申请");
            }
            BasApplicationChangeDO first = changes.selectFirstChange(tenant, existing.getId());
            String original = first == null ? existing.getDetails() : first.getBeforeDetails();
            if (!readDetails(original).equals(details)) {
                throw exception(PROJECT_METHOD_CONFLICT, "此提交已发号，请从申请记录查看");
            }
            return response(existing, users.names(tenant, List.of(applicant)));
        }
        BasTenantRules.Platform platform = BasTenantRules.forTenant(tenant).requirePlatform(details.platform());
        validateDirector(tenant, details);
        BasApplicationDO row = new BasApplicationDO();
        row.setId(requestId.toString());
        row.setTenantId(tenant);
        row.setApplicantId(applicant);
        row.setBasNo(issueNumber(tenant, platform) + (details.blind() ? "-Blind" : ""));
        row.setDetails(JsonUtils.toJsonString(details));
        applications.insertApplication(row);
        return get(tenant, requestId);
    }

    public PageResult<BasApplicationRespVO> page(long tenant, @Valid BasApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        long total = applications.countApplications(tenant, filter);
        List<BasApplicationDO> rows = applications.selectApplications(tenant, filter,
                (long) (filter.getPageNo() - 1) * filter.getPageSize(), filter.getPageSize());
        return new PageResult<>(responses(tenant, rows), total);
    }

    @Transactional(readOnly = true)
    public List<BasApplicationRespVO> export(long tenant, @Valid BasApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        return responses(tenant, applications.selectApplications(tenant, filter, null, null));
    }

    public BasApplicationRespVO get(long tenant, UUID id) {
        BasApplicationDO row = requireRecord(tenant, id.toString());
        return responses(tenant, List.of(row)).get(0);
    }

    @Transactional(rollbackFor = Exception.class)
    public void change(long tenant, long actor, UUID id, int revision, @Valid BasApplicationDetailsVO details) {
        checkTenant(tenant);
        validateSponsorNumber(tenant, details);
        applications.lockApplication(tenant, id.toString());
        changeLocked(tenant, actor, requireRecord(tenant, id.toString()), revision, details, false);
    }

    @Transactional(rollbackFor = Exception.class)
    public void replaceDirectors(long tenant, long actor, @Valid BasApplicationReplaceDirectorsReqVO request) {
        checkTenant(tenant);
        List<BasApplicationSelectedReqVO> selected = request.selected();
        if (selected.stream().map(BasApplicationSelectedReqVO::id).distinct().count() != selected.size()) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请勾选不同的 BAS 单据");
        }
        String director = users.requireActive(tenant, request.newDirectorId()).getNickname();
        // 固定加锁顺序，任意一条校验失败均回滚整批修改。
        for (BasApplicationSelectedReqVO item : selected.stream()
                .sorted(Comparator.comparing(value -> value.id().toString())).toList()) {
            applications.lockApplication(tenant, item.id().toString());
            BasApplicationDO current = requireRecord(tenant, item.id().toString());
            BasApplicationDetailsVO before = readDetails(current.getDetails());
            validateSponsorNumber(tenant, before);
            BasApplicationDetailsVO after = new BasApplicationDetailsVO(before.contractNo(), before.platform(),
                    before.authority(), before.methodNo(), before.sponsorStudyNo(), before.studyType(),
                    before.sponsor(), before.analyte(), before.studyTitle(), director, before.compliant(),
                    before.studyNumber(), before.matrixType(), before.blind(), before.geneticResources(), before.notes(), request.newDirectorId());
            changeLocked(tenant, actor, current, item.revision(), after, true);
        }
    }

    public List<BasApplicationChangeRespVO> history(long tenant, UUID id) {
        requireRecord(tenant, id.toString());
        return changeResponses(tenant, changes.selectHistory(tenant, id.toString()));
    }

    public PageResult<BasApplicationChangeRespVO> inbox(long tenant, long user, int page, int size) {
        requireCoordinator(tenant, user);
        return new PageResult<>(changeResponses(tenant,
                changes.selectInbox(tenant, (long) (page - 1) * size, size)), changes.countInbox(tenant));
    }

    @Transactional(rollbackFor = Exception.class)
    public void handle(long tenant, long coordinator, @Valid BasApplicationHandleReqVO request) {
        requireCoordinator(tenant, coordinator);
        BasApplicationChangeDO change = requireChange(tenant, request.id());
        applications.lockApplication(tenant, change.getApplicationId());
        change = requireChange(tenant, request.id());
        if (!"PENDING".equals(change.getDecision()) || !Boolean.TRUE.equals(change.getNotifyCoordinator())
                || change.getHandledAt() != null) {
            throw exception(PROJECT_METHOD_CONFLICT, "这条变更无需处理或已经处理");
        }
        if ("APPROVE".equals(request.action())) {
            BasApplicationDO current = requireRecord(tenant, change.getApplicationId());
            if (!Boolean.TRUE.equals(current.getPendingChange())
                    || !current.getBasNo().equals(change.getBeforeNo())
                    || !readDetails(current.getDetails()).equals(readDetails(change.getBeforeDetails()))) {
                throw exception(PROJECT_METHOD_CONFLICT, "原单据已变化，请刷新后再处理");
            }
            BasApplicationDetailsVO after = readDetails(change.getAfterDetails());
            BasApplicationDetailsVO before = readDetails(current.getDetails());
            validatePlatformChange(tenant, before, after);
            validateSponsorNumber(tenant, after);
            if (directorChanged(before, after)) {
                validateDirector(tenant, after);
            }
            change.setDesignationVersion(current.getDesignationVersion() + 1);
            applyChange(current, change.getAfterNo(), after, change.getDesignationVersion());
            change.setDecision("APPLIED");
        } else if ("REJECT".equals(request.action())) {
            if (request.note() == null || request.note().isBlank()) {
                throw exception(PROJECT_METHOD_INVALID_REQUEST, "请填写拒绝原因");
            }
            change.setDecision("REJECTED");
        } else {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择同意或拒绝");
        }
        change.setHandledBy(coordinator);
        change.setHandledAt(OffsetDateTime.now(TIME_ZONE));
        change.setHandlingNote(request.note());
        if (changes.handleChange(change) != 1) {
            throw exception(PROJECT_METHOD_CONFLICT, "变更已由其他协调员处理");
        }
    }

    public record DesignationFile(String filename, String contentType, byte[] content) {
    }

    @Transactional(rollbackFor = Exception.class)
    public DesignationFile designation(long tenant, UUID id, String format, String reviewerName) throws IOException {
        checkTenant(tenant);
        if (!"pdf".equals(format) && !"docx".equals(format)) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择 PDF 或 Word 格式");
        }
        // 批注人是本次打印的管理层署名，不绑定账号，不写回项目或审批记录。
        String reviewer = Objects.requireNonNullElse(reviewerName, "").strip();
        if (reviewer.isEmpty() || reviewer.length() > 100 || reviewer.chars().anyMatch(Character::isISOControl)) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请输入有效的批注人姓名（最多 100 字）");
        }
        // 下载和变更使用同一把行锁，防止检查后又产生待审批变更。
        applications.lockApplication(tenant, id.toString());
        BasApplicationDO row = requireRecord(tenant, id.toString());
        if (Boolean.TRUE.equals(row.getPendingChange())) {
            throw exception(PROJECT_METHOD_CONFLICT, "变更待审批，暂不能下载任命书");
        }
        // 旧版 SA 单独修改申办方项目号时未刷新任命书快照，下载统一读取已生效的登记信息。
        BasApplicationDetailsVO details = readDetails(row.getDetails());
        if (details.studyDirector() == null || details.studyDirector().isBlank()) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请先补全专题负责人，再下载任命书");
        }
        String sponsorNo = validateSponsorNumber(tenant, details);
        String filename = (row.getBasNo() + "-专题负责人的任命-" + reviewer)
                .replaceAll("[\\\\/:*?\"<>|]", "_") + "." + format;
        byte[] word = templates.render(tenant, row, details, sponsorNo, reviewer);
        if ("pdf".equals(format)) {
            return new DesignationFile(filename, "application/pdf", converter.toPdf(word, "docx"));
        }
        return new DesignationFile(filename,
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", word);
    }

    private void changeLocked(long tenant, long actor, BasApplicationDO current, int revision,
                              BasApplicationDetailsVO details, boolean batchDirectorChange) {
        if (Boolean.TRUE.equals(current.getPendingChange()) || current.getRevision() != revision) {
            throw exception(PROJECT_METHOD_CONFLICT, "记录已变化或已有变更待审批，请刷新后再操作");
        }
        BasApplicationDetailsVO before = readDetails(current.getDetails());
        if (before.equals(details)) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请至少修改一项登记信息");
        }
        validatePlatformChange(tenant, before, details);
        List<String> approvalFields = new ArrayList<>();
        if (!Objects.equals(before.studyType(), details.studyType())) {
            approvalFields.add("项目类型");
        }
        if (!Objects.equals(before.sponsor(), details.sponsor())) {
            approvalFields.add("申办方");
        }
        if (!Objects.equals(before.sponsorStudyNo(), details.sponsorStudyNo())) {
            approvalFields.add("申办方项目号");
        }
        String number = current.getBasNo();
        if (!Objects.equals(before.blind(), details.blind())) {
            approvalFields.add("涉盲状态");
            // 历史空值首次补录不改变原项目号。
            if (before.blind() != null) {
                number = number.replaceFirst("-Blind$", "") + (Boolean.TRUE.equals(details.blind()) ? "-Blind" : "");
            }
        }
        boolean directorChange = directorChanged(before, details);
        if (directorChange && !batchDirectorChange) {
            validateDirector(tenant, details);
        }
        if (directorChange) {
            approvalFields.add("专题负责人");
        }
        boolean pending = !approvalFields.isEmpty();
        BasApplicationChangeDO change = new BasApplicationChangeDO();
        change.setApplicationId(current.getId());
        change.setTenantId(tenant);
        change.setRequestedBy(actor);
        change.setBeforeNo(current.getBasNo());
        change.setAfterNo(number);
        change.setBeforeDetails(current.getDetails());
        change.setAfterDetails(JsonUtils.toJsonString(details));
        change.setDecision(pending ? "PENDING" : "APPLIED");
        change.setNotifyCoordinator(pending);
        change.setRegenerate(pending);
        changes.insertChange(change);
        if (!pending) {
            applyChange(current, number, details, null);
            return;
        }
        String beforeNo = current.getBasNo();
        String action = batchDirectorChange ? "批量更换负责人待审批"
                : String.join("、", approvalFields) + "变更待审批";
        for (Long recipient : users.coordinatorIds(tenant)) {
            notifications.sendSingleMessageToAdmin(new NotifySendSingleToUserReqDTO().setUserId(recipient)
                    .setTemplateCode("bas-sop-change").setTemplateParams(Map.of("basNo", beforeNo, "action", action)));
        }
        events.publishEvent(new BasMailNotificationService.ChangeNotice(tenant, current.getDocumentNo(), beforeNo, action));
    }

    private void applyChange(BasApplicationDO row, String number, BasApplicationDetailsVO details, Integer version) {
        int revision = row.getRevision();
        if (version != null) {
            row.setDesignationDetails(JsonUtils.toJsonString(details));
            row.setDesignationVersion(version);
        } else if (row.getDesignationDetails() == null) {
            row.setDesignationDetails(row.getDetails());
        }
        row.setBasNo(number);
        row.setDetails(JsonUtils.toJsonString(details));
        if (applications.updateApplication(row, revision) != 1) {
            throw exception(PROJECT_METHOD_CONFLICT, "记录已变化，请刷新后重试");
        }
    }

    private BasApplicationDO requireRecord(long tenant, String id) {
        checkTenant(tenant);
        BasApplicationDO row = applications.selectApplication(tenant, id);
        if (row == null) {
            throw exception(PROJECT_METHOD_NOT_EXISTS, "未找到 BAS 号申请记录");
        }
        return row;
    }

    private BasApplicationChangeDO requireChange(long tenant, long id) {
        BasApplicationChangeDO change = changes.selectChange(tenant, id);
        if (change == null) {
            throw exception(PROJECT_METHOD_NOT_EXISTS, "未找到 BAS 变更");
        }
        return change;
    }

    private void requireCoordinator(long tenant, long user) {
        checkTenant(tenant);
        if (!users.canCoordinate(user)) {
            throw exception(PROJECT_METHOD_FORBIDDEN, "需要 BAS 变更审批权限");
        }
    }

    private List<BasApplicationRespVO> responses(long tenant, List<BasApplicationDO> rows) {
        var ids = rows.stream().map(BasApplicationDO::getApplicantId).filter(Objects::nonNull).distinct().toList();
        Map<Long, AdminUserRespDTO> names = ids.isEmpty() ? Map.of() : users.names(tenant, ids);
        return rows.stream().map(row -> response(row, names)).toList();
    }

    private BasApplicationRespVO response(BasApplicationDO row, Map<Long, AdminUserRespDTO> names) {
        return new BasApplicationRespVO(UUID.fromString(row.getId()), row.getBasNo(), readDetails(row.getDetails()),
                row.getCreatedAt() == null ? null : row.getCreatedAt().toInstant().toEpochMilli(),
                row.getRevision(), row.getDesignationVersion(),
                Boolean.TRUE.equals(row.getPendingChange()), row.getApplicantId(),
                ProjectMethodUsers.name(names, row.getApplicantId()), row.getDocumentNo().toString());
    }

    private List<BasApplicationChangeRespVO> changeResponses(long tenant, List<BasApplicationChangeDO> rows) {
        Set<Long> ids = new HashSet<>();
        for (BasApplicationChangeDO row : rows) {
            ids.add(row.getRequestedBy());
            if (row.getHandledBy() != null) {
                ids.add(row.getHandledBy());
            }
        }
        var names = users.names(tenant, ids);
        return rows.stream().map(row -> new BasApplicationChangeRespVO(row.getId().toString(),
                UUID.fromString(row.getApplicationId()), row.getBeforeNo(), row.getAfterNo(),
                readDetails(row.getBeforeDetails()), readDetails(row.getAfterDetails()), row.getDecision(),
                row.getNotifyCoordinator(), row.getRegenerate(), row.getDesignationVersion(),
                row.getRequestedAt().toInstant().toEpochMilli(), ProjectMethodUsers.name(names, row.getRequestedBy()),
                row.getHandledAt() == null ? null : row.getHandledAt().toInstant().toEpochMilli(),
                ProjectMethodUsers.name(names, row.getHandledBy()), row.getHandlingNote(), row.getDocumentNo().toString()))
                .toList();
    }

    private static BasApplicationDetailsVO readDetails(String value) {
        return JsonUtils.parseObject(value, BasApplicationDetailsVO.class);
    }

    private static void prepareFilter(long tenant, BasApplicationPageReqVO filter) {
        checkTenant(tenant);
        if (filter.getStudyType() != null && !filter.getStudyType().isEmpty()) {
            BasTenantRules.forTenant(tenant).requireStudyType(filter.getStudyType());
        }
        if (filter.getCreatedFrom() != null && filter.getCreatedTo() != null
                && filter.getCreatedFrom().isAfter(filter.getCreatedTo())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "申请时间的开始日期不能晚于结束日期");
        }
        filter.setKeyword(filter.getKeyword() == null ? "" : filter.getKeyword().strip());
        filter.setDirector(filter.getDirector() == null ? null : filter.getDirector().strip());
    }

    private static boolean directorChanged(BasApplicationDetailsVO before, BasApplicationDetailsVO after) {
        return !Objects.equals(before.studyDirector(), after.studyDirector())
                || !Objects.equals(before.studyDirectorId(), after.studyDirectorId());
    }

    private void validateDirector(long tenant, BasApplicationDetailsVO details) {
        if (details.studyDirectorId() == null) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择当前租户的专题负责人");
        }
        String nickname = users.requireActive(tenant, details.studyDirectorId()).getNickname();
        if (details.studyDirector() == null || !nickname.strip().equals(details.studyDirector().strip())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "专题负责人姓名已变化，请重新选择");
        }
    }

    private static String validateSponsorNumber(long tenant, BasApplicationDetailsVO details) {
        BasStudyTypeRespVO type = BasTenantRules.forTenant(tenant).requireStudyType(details.studyType());
        if (!type.useSponsorNumber()) {
            return "NA";
        }
        String sponsor = details.sponsorStudyNo() == null ? "" : details.sponsorStudyNo().strip();
        if (sponsor.isEmpty() || "NA".equalsIgnoreCase(sponsor)) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, type.name() + "必须填写有效的申办方项目号");
        }
        return sponsor;
    }

    private static void validatePlatformChange(long tenant, BasApplicationDetailsVO before, BasApplicationDetailsVO after) {
        if (Objects.equals(before.platform(), after.platform())) {
            return;
        }
        if (before.platform() != null && !before.platform().isBlank()) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "项目号已生成，所属平台不可修改");
        }
        BasTenantRules.forTenant(tenant).requirePlatform(after.platform());
    }

    private String issueNumber(long tenant, BasTenantRules.Platform platform) {
        int year = Year.now(TIME_ZONE).getValue();
        String series = platform.series();
        Integer sequence = counters.nextNumber(tenant, year, series);
        if (sequence == null) {
            throw exception(PROJECT_METHOD_CONFLICT, "本年度 " + series + " 项目流水已用完，请联系管理员");
        }
        return platform.number(year, sequence);
    }
}
