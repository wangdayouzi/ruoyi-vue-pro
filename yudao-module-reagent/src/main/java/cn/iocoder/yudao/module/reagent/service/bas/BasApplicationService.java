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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.ZoneId;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

    @Transactional(rollbackFor = Exception.class)
    public BasApplicationRespVO submit(long tenant, long applicant, UUID requestId,
                                       @Valid BasApplicationDetailsVO details) {
        checkTenant(tenant);
        validateDetails(details);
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
        validateDirector(tenant, details);
        BasApplicationDO row = new BasApplicationDO();
        row.setId(requestId.toString());
        row.setTenantId(tenant);
        row.setApplicantId(applicant);
        row.setBasNo(issueNumber(tenant, details.platform()) + (details.blind() ? "-Blind" : ""));
        row.setDetails(JsonUtils.toJsonString(details));
        applications.insertApplication(row);
        return get(tenant, applicant, requestId);
    }

    public PageResult<BasApplicationRespVO> page(long tenant, long user, @Valid BasApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        Long owner = users.canCoordinate(user) ? null : user;
        long total = applications.countApplications(tenant, owner, filter);
        List<BasApplicationDO> rows = applications.selectApplications(tenant, owner, filter,
                (long) (filter.getPageNo() - 1) * filter.getPageSize(), filter.getPageSize());
        return new PageResult<>(responses(tenant, rows), total);
    }

    @Transactional(readOnly = true)
    public List<BasApplicationRespVO> export(long tenant, long user, @Valid BasApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        Long owner = users.canCoordinate(user) ? null : user;
        return responses(tenant, applications.selectApplications(tenant, owner, filter, null, null));
    }

    public BasApplicationRespVO get(long tenant, long user, UUID id) {
        BasApplicationDO row = requireVisible(tenant, user, id.toString());
        return response(row, users.names(tenant, List.of(row.getApplicantId())));
    }

    @Transactional(rollbackFor = Exception.class)
    public void change(long tenant, long actor, UUID id, int revision, @Valid BasApplicationDetailsVO details) {
        checkTenant(tenant);
        validateDetails(details);
        applications.lockApplication(tenant, id.toString());
        changeLocked(tenant, actor, requireVisible(tenant, actor, id.toString()), revision, details, false);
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
            BasApplicationDO current = requireVisible(tenant, actor, item.id().toString());
            BasApplicationDetailsVO before = readDetails(current.getDetails());
            BasApplicationDetailsVO after = new BasApplicationDetailsVO(before.contractNo(), before.platform(),
                    before.authority(), before.methodNo(), before.sponsorStudyNo(), before.studyType(),
                    before.sponsor(), before.analyte(), before.studyTitle(), director, before.compliant(),
                    before.studyNumber(), before.matrixType(), before.blind(), before.geneticResources(), before.notes(), request.newDirectorId());
            changeLocked(tenant, actor, current, item.revision(), after, true);
        }
    }

    public List<BasApplicationChangeRespVO> history(long tenant, long user, UUID id) {
        requireVisible(tenant, user, id.toString());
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
            requireSamePlatform(readDetails(current.getDetails()), after);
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

    public record DesignationFile(String filename, byte[] content) {
    }

    @Transactional(rollbackFor = Exception.class)
    public DesignationFile designation(long tenant, long user, UUID id) throws IOException {
        checkTenant(tenant);
        // 下载和变更使用同一把行锁，防止检查后又产生待审批变更。
        applications.lockApplication(tenant, id.toString());
        BasApplicationDO row = requireVisible(tenant, user, id.toString());
        if (Boolean.TRUE.equals(row.getPendingChange())) {
            throw exception(PROJECT_METHOD_CONFLICT, "变更待审批，暂不能下载任命书");
        }
        // 旧版 SA 单独修改申办方项目号时未刷新任命书快照，下载统一读取已生效的登记信息。
        BasApplicationDetailsVO details = readDetails(row.getDetails());
        String sponsorNo = "SA".equals(details.studyType()) ? details.sponsorStudyNo().strip() : "NA";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String manager : List.of("祝永琴", "胡国清")) {
                String filename = row.getBasNo() + "-专题负责人的任命-" + manager;
                byte[] word = BasDesignationTemplate.render(
                        row.getBasNo(), sponsorNo, details.studyDirector().strip(), manager);
                byte[] pdf = converter.toPdf(word, "docx");
                zip.putNextEntry(new ZipEntry(filename + ".docx"));
                zip.write(word);
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry(filename + ".pdf"));
                zip.write(pdf);
                zip.closeEntry();
            }
        }
        return new DesignationFile(row.getBasNo() + "-专题负责人的任命.zip", bytes.toByteArray());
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
        requireSamePlatform(before, details);
        boolean blindChange = !before.blind().equals(details.blind());
        boolean sponsorChange = !Objects.equals(before.sponsorStudyNo(), details.sponsorStudyNo());
        boolean pending = blindChange || sponsorChange || batchDirectorChange;
        boolean directorChange = !before.studyDirector().equals(details.studyDirector())
                || !Objects.equals(before.studyDirectorId(), details.studyDirectorId());
        if (directorChange && !batchDirectorChange) {
            validateDirector(tenant, details);
        }
        boolean regenerate = pending || !before.studyType().equals(details.studyType()) || directorChange;
        String number = current.getBasNo().replaceFirst("-Blind$", "");
        if (details.blind()) {
            number += "-Blind";
        }
        Integer version = regenerate && !pending ? current.getDesignationVersion() + 1 : null;
        BasApplicationChangeDO change = new BasApplicationChangeDO();
        change.setApplicationId(current.getId());
        change.setTenantId(tenant);
        change.setRequestedBy(actor);
        change.setBeforeNo(current.getBasNo());
        change.setAfterNo(number);
        change.setBeforeDetails(current.getDetails());
        change.setAfterDetails(JsonUtils.toJsonString(details));
        change.setDecision(pending ? "PENDING" : "APPLIED");
        change.setNotifyCoordinator(regenerate);
        change.setRegenerate(regenerate);
        change.setDesignationVersion(version);
        changes.insertChange(change);
        String beforeNo = current.getBasNo();
        if (!pending) {
            applyChange(current, number, details, version);
        }
        if (regenerate) {
            String action = changeNotice(batchDirectorChange, blindChange, sponsorChange);
            for (Long recipient : users.coordinatorIds(tenant)) {
                notifications.sendSingleMessageToAdmin(new NotifySendSingleToUserReqDTO().setUserId(recipient)
                        .setTemplateCode("bas-sop-change").setTemplateParams(Map.of("basNo", beforeNo, "action", action)));
            }
            events.publishEvent(new BasMailNotificationService.ChangeNotice(tenant, current.getDocumentNo(), beforeNo, action));
        }
    }

    private static String changeNotice(boolean batchDirectorChange, boolean blindChange, boolean sponsorChange) {
        if (batchDirectorChange) {
            return "批量更换负责人待审批";
        }
        if (sponsorChange) {
            return blindChange ? "申办方项目号及涉盲变更待审批" : "申办方项目号变更待审批";
        }
        return blindChange ? "涉盲变更待审批" : "BAS 登记信息已更新";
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

    private BasApplicationDO requireVisible(long tenant, long user, String id) {
        BasApplicationDO row = requireRecord(tenant, id);
        if (!Long.valueOf(user).equals(row.getApplicantId()) && !users.canCoordinate(user)) {
            throw exception(PROJECT_METHOD_NOT_EXISTS, "未找到 BAS 号申请记录");
        }
        return row;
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
        var names = users.names(tenant, rows.stream().map(BasApplicationDO::getApplicantId).distinct().toList());
        return rows.stream().map(row -> response(row, names)).toList();
    }

    private BasApplicationRespVO response(BasApplicationDO row, Map<Long, AdminUserRespDTO> names) {
        return new BasApplicationRespVO(UUID.fromString(row.getId()), row.getBasNo(), readDetails(row.getDetails()),
                row.getCreatedAt().toInstant().toEpochMilli(), row.getRevision(), row.getDesignationVersion(),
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
        if (filter.getCreatedFrom() != null && filter.getCreatedTo() != null
                && filter.getCreatedFrom().isAfter(filter.getCreatedTo())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "申请时间的开始日期不能晚于结束日期");
        }
        filter.setKeyword(filter.getKeyword() == null ? "" : filter.getKeyword().strip());
        filter.setDirector(filter.getDirector() == null ? null : filter.getDirector().strip());
    }

    private void validateDirector(long tenant, BasApplicationDetailsVO details) {
        if (details.studyDirectorId() != null
                && !users.requireActive(tenant, details.studyDirectorId()).getNickname().equals(details.studyDirector())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "专题负责人姓名已变化，请重新选择");
        }
    }

    private static void validateDetails(BasApplicationDetailsVO details) {
        platformNumber(details.platform(), 0, 1);
        String sponsor = details.sponsorStudyNo() == null ? "" : details.sponsorStudyNo().strip();
        if ("SA".equals(details.studyType()) && (sponsor.isEmpty() || "NA".equalsIgnoreCase(sponsor))) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "样品分析必须填写有效的申办方项目号");
        }
    }

    private static void requireSamePlatform(BasApplicationDetailsVO before, BasApplicationDetailsVO after) {
        if (!Objects.equals(before.platform(), after.platform())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "项目号已生成，所属平台不可修改");
        }
    }

    private static String series(long tenant, String platform) {
        return tenant == 124 && "生化免疫实验室".equals(platform.strip()) ? "BIL" : "BAS";
    }

    private String issueNumber(long tenant, String platform) {
        int year = Year.now(TIME_ZONE).getValue();
        String series = series(tenant, platform);
        Integer sequence = counters.nextNumber(tenant, year, series);
        if (sequence == null) {
            throw exception(PROJECT_METHOD_CONFLICT, "本年度 " + series + " 项目流水尚未初始化或已用完，请联系管理员");
        }
        return platformNumber(platform, year, sequence);
    }

    private static String platformNumber(String platform, int year, int sequence) {
        return switch (platform.strip()) {
            case "宁波小分子平台" -> String.format(Locale.ROOT, "MS%02dBAS%04d", year % 100, sequence);
            case "宁波免疫平台" -> String.format(Locale.ROOT, "%02dBAS%04d", year % 100, sequence);
            case "生化免疫实验室" -> String.format(Locale.ROOT, "%02dBIL%04d", year % 100, sequence);
            default -> throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择有效的所属平台");
        };
    }
}
