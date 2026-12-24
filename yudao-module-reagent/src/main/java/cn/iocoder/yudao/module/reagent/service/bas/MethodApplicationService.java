package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.*;
import cn.iocoder.yudao.module.reagent.dal.dataobject.MethodApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.ProjectMethodRequestMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.MethodApplicationMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.MethodCounterMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.MethodApplicationHistoryMapper;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import java.time.Year;
import java.time.ZoneId;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.reagent.enums.ErrorCodeConstants.*;
import static cn.iocoder.yudao.module.reagent.service.bas.ProjectMethodUsers.checkTenant;

@Service
@Validated
@RequiredArgsConstructor
public class MethodApplicationService {
    private final MethodApplicationMapper applications;
    private final MethodCounterMapper counters;
    private final MethodApplicationHistoryMapper history;
    private final ProjectMethodRequestMapper requestLocks;
    private final ProjectMethodUsers users;

    @Transactional(rollbackFor = Exception.class)
    public MethodApplicationRespVO create(long tenant, long user, UUID requestId,
                                          @Valid MethodApplicationSaveReqVO details) {
        checkTenant(tenant);
        requestLocks.lockRequest("method:" + requestId);
        MethodApplicationDO existing = applications.selectByRequest(tenant, user, requestId.toString());
        if (existing != null) {
            if (!details.equals(JsonUtils.parseObject(existing.getSubmittedDetails(), MethodApplicationSaveReqVO.class))) {
                throw exception(PROJECT_METHOD_CONFLICT, "本次申请已发号，请刷新列表查看");
            }
            return response(existing, users.names(tenant, List.of(user)));
        }
        String director = users.requireActive(tenant, details.directorId()).getNickname();
        int year = Year.now(ZoneId.of("Asia/Shanghai")).getValue();
        String series = switch (Objects.requireNonNullElse(details.platform(), "")) {
            case "生物分析部" -> "BASM";
            case "生化平台" -> "BILM";
            default -> throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择方法所属平台");
        };
        Integer sequence = counters.nextNumber(tenant, year, series);
        if (sequence == null) {
            throw exception(PROJECT_METHOD_CONFLICT, "该平台本年度方法号流水已用完");
        }
        MethodApplicationDO row = new MethodApplicationDO();
        row.setRequestId(requestId.toString());
        row.setTenantId(tenant);
        row.setApplicantId(user);
        row.setMethodNo(String.format(Locale.ROOT, "%02d%s%03d", year % 100, series, sequence));
        row.setDraftNo("Draft" + row.getMethodNo());
        setDetails(row, details, director);
        row.setSubmittedDetails(JsonUtils.toJsonString(details));
        applications.insertApplication(row);
        return get(tenant, user, row.getId());
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(long tenant, long user, long id, int revision, @Valid MethodApplicationSaveReqVO details) {
        MethodApplicationDO row = requireVisible(tenant, user, id);
        if (row.getRevision() != revision) {
            throw exception(PROJECT_METHOD_CONFLICT, "记录已被修改，请刷新后重试");
        }
        if (details.platform() != null && !platformOf(row).equals(details.platform())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "方法号已生成，所属平台不可修改");
        }
        var before = snapshot(row);
        String director = Objects.equals(row.getDirectorId(), details.directorId())
                ? row.getDirectorName() : users.requireActive(tenant, details.directorId()).getNickname();
        setDetails(row, details, director);
        var after = snapshot(row);
        if (before.equals(after)) {
            return;
        }
        if (applications.updateApplication(row, revision) != 1) {
            throw exception(PROJECT_METHOD_CONFLICT, "记录已被修改，请刷新后重试");
        }
        history.insert(tenant, id, user, JsonUtils.toJsonString(before), JsonUtils.toJsonString(after));
    }

    public List<MethodApplicationHistoryRespVO> history(long tenant, long user, long id) {
        requireVisible(tenant, user, id);
        var rows = history.selectHistory(tenant, id);
        var names = users.names(tenant, rows.stream().map(row -> row.getOperatorId()).distinct().toList());
        return rows.stream().map(row -> new MethodApplicationHistoryRespVO(
                ProjectMethodUsers.name(names, row.getOperatorId()), row.getChangedAt().toInstant().toEpochMilli(),
                JsonUtils.parseObject(row.getBeforeDetails(), MethodApplicationHistoryRespVO.Details.class),
                JsonUtils.parseObject(row.getAfterDetails(), MethodApplicationHistoryRespVO.Details.class))).toList();
    }

    private static MethodApplicationHistoryRespVO.Details snapshot(MethodApplicationDO row) {
        return new MethodApplicationHistoryRespVO.Details(row.getSponsor(), row.getAnalyte(), row.getMethodTitle(),
                row.getDirectorId(), row.getDirectorName());
    }

    public PageResult<MethodApplicationRespVO> page(long tenant, long user, @Valid MethodApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        Long owner = users.canCoordinate(user) ? null : user;
        long total = applications.countApplications(tenant, owner, filter);
        List<MethodApplicationDO> rows = applications.selectApplications(tenant, owner, filter,
                (long) (filter.getPageNo() - 1) * filter.getPageSize(), filter.getPageSize());
        return new PageResult<>(responses(tenant, rows), total);
    }

    @Transactional(readOnly = true)
    public List<MethodApplicationRespVO> export(long tenant, long user, @Valid MethodApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        Long owner = users.canCoordinate(user) ? null : user;
        return responses(tenant, applications.selectApplications(tenant, owner, filter, null, null));
    }

    private MethodApplicationRespVO get(long tenant, long user, long id) {
        MethodApplicationDO row = requireVisible(tenant, user, id);
        return response(row, users.names(tenant, List.of(row.getApplicantId())));
    }

    private MethodApplicationDO requireVisible(long tenant, long user, long id) {
        checkTenant(tenant);
        MethodApplicationDO row = applications.selectApplication(tenant, id);
        if (row == null || (!Long.valueOf(user).equals(row.getApplicantId()) && !users.canCoordinate(user))) {
            throw exception(PROJECT_METHOD_NOT_EXISTS, "方法号申请不存在或无权访问");
        }
        return row;
    }

    private List<MethodApplicationRespVO> responses(long tenant, List<MethodApplicationDO> rows) {
        var names = users.names(tenant, rows.stream().map(MethodApplicationDO::getApplicantId).distinct().toList());
        return rows.stream().map(row -> response(row, names)).toList();
    }

    private MethodApplicationRespVO response(MethodApplicationDO row, Map<Long, AdminUserRespDTO> names) {
        return new MethodApplicationRespVO(row.getId().toString(), row.getMethodNo(), row.getDraftNo(), platformOf(row),
                row.getSponsor(), row.getAnalyte(), row.getMethodTitle(), row.getDirectorId(), row.getDirectorName(),
                row.getApplicantId(), ProjectMethodUsers.name(names, row.getApplicantId()),
                row.getCreatedAt().toInstant().toEpochMilli(), row.getRevision());
    }

    // 方法号不可变，旧版 BASM 记录也可直接识别所属平台。
    private static String platformOf(MethodApplicationDO row) {
        return row.getMethodNo().startsWith("BILM", 2) ? "生化平台" : "生物分析部";
    }

    private static void setDetails(MethodApplicationDO row, MethodApplicationSaveReqVO details, String director) {
        row.setSponsor(details.sponsor() == null ? "" : details.sponsor().strip());
        row.setAnalyte(details.analyte() == null ? "" : details.analyte().strip());
        row.setMethodTitle(details.methodTitle().strip());
        row.setDirectorId(details.directorId());
        row.setDirectorName(director);
    }

    private static void prepareFilter(long tenant, MethodApplicationPageReqVO filter) {
        checkTenant(tenant);
        filter.setKeyword(filter.getKeyword() == null ? "" : filter.getKeyword().strip());
    }
}
