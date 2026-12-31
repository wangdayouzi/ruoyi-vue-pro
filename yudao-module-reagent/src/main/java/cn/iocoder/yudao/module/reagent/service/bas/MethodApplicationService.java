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
        String director = requireDirectorName(tenant, details.directorId());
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
        return response(requireRecord(tenant, row.getId()), users.names(tenant, List.of(user)));
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(long tenant, long user, long id, int revision, @Valid MethodApplicationSaveReqVO details) {
        MethodApplicationDO row = requireRecord(tenant, id);
        if (row.getRevision() != revision) {
            throw exception(PROJECT_METHOD_CONFLICT, "记录已被修改，请刷新后重试");
        }
        if (details.platform() != null && !details.platform().equals(platformOf(row))) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "方法号已生成，所属平台不可修改");
        }
        var before = snapshot(row);
        // 期初仅有姓名时，编辑其他字段沿用数据库中的原姓名。新增或换人必须选择有效账号。
        String director = Objects.equals(row.getDirectorId(), details.directorId())
                ? row.getDirectorName() : requireDirectorName(tenant, details.directorId());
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

    public List<MethodApplicationHistoryRespVO> history(long tenant, long id) {
        requireRecord(tenant, id);
        var rows = history.selectHistory(tenant, id);
        var names = users.names(tenant, rows.stream().map(row -> row.getOperatorId()).distinct().toList());
        return rows.stream().map(row -> new MethodApplicationHistoryRespVO(
                ProjectMethodUsers.name(names, row.getOperatorId()), row.getChangedAt().toInstant().toEpochMilli(),
                JsonUtils.parseObject(row.getBeforeDetails(), MethodApplicationHistoryRespVO.Details.class),
                JsonUtils.parseObject(row.getAfterDetails(), MethodApplicationHistoryRespVO.Details.class))).toList();
    }

    private static MethodApplicationHistoryRespVO.Details snapshot(MethodApplicationDO row) {
        return new MethodApplicationHistoryRespVO.Details(row.getSponsor(), row.getAnalyte(), row.getMethodTitle(),
                row.getDirectorId(), row.getDirectorName(), row.getRemark());
    }

    public PageResult<MethodApplicationRespVO> page(long tenant, @Valid MethodApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        long total = applications.countApplications(tenant, filter);
        List<MethodApplicationDO> rows = applications.selectApplications(tenant, filter,
                (long) (filter.getPageNo() - 1) * filter.getPageSize(), filter.getPageSize());
        return new PageResult<>(responses(tenant, rows), total);
    }

    @Transactional(readOnly = true)
    public List<MethodApplicationRespVO> export(long tenant, @Valid MethodApplicationPageReqVO filter) {
        prepareFilter(tenant, filter);
        return responses(tenant, applications.selectApplications(tenant, filter, null, null));
    }

    private MethodApplicationDO requireRecord(long tenant, long id) {
        checkTenant(tenant);
        MethodApplicationDO row = applications.selectApplication(tenant, id);
        if (row == null) {
            throw exception(PROJECT_METHOD_NOT_EXISTS, "方法号申请不存在或无权访问");
        }
        return row;
    }

    private List<MethodApplicationRespVO> responses(long tenant, List<MethodApplicationDO> rows) {
        var ids = rows.stream().map(MethodApplicationDO::getApplicantId).filter(Objects::nonNull).distinct().toList();
        Map<Long, AdminUserRespDTO> names = ids.isEmpty() ? Map.of() : users.names(tenant, ids);
        return rows.stream().map(row -> response(row, names)).toList();
    }

    private MethodApplicationRespVO response(MethodApplicationDO row, Map<Long, AdminUserRespDTO> names) {
        return new MethodApplicationRespVO(row.getId().toString(), row.getMethodNo(), row.getDraftNo(), platformOf(row),
                row.getSponsor(), row.getAnalyte(), row.getMethodTitle(), row.getDirectorId(), row.getDirectorName(), row.getRemark(),
                row.getApplicantId(), ProjectMethodUsers.name(names, row.getApplicantId()),
                row.getCreatedAt() == null ? null : row.getCreatedAt().toInstant().toEpochMilli(), row.getRevision());
    }

    private static String platformOf(MethodApplicationDO row) {
        // 平台随发号时的快照锁定。期初明确写入 JSON null，只有早期未包含此字段的系统单据按旧规则回显。
        if (row.getSubmittedDetails() != null) {
            var platform = JsonUtils.parseTree(row.getSubmittedDetails()).get("platform");
            if (platform != null) {
                return platform.asText(null);
            }
        }
        return row.getMethodNo().startsWith("BILM", 2) ? "生化平台" : "生物分析部";
    }

    private String requireDirectorName(long tenant, Long id) {
        if (id == null) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "请选择当前租户的专题负责人");
        }
        return users.requireActive(tenant, id).getNickname();
    }

    private static void setDetails(MethodApplicationDO row, MethodApplicationSaveReqVO details, String director) {
        row.setSponsor(details.sponsor() == null ? "" : details.sponsor().strip());
        row.setAnalyte(details.analyte() == null ? "" : details.analyte().strip());
        row.setMethodTitle(details.methodTitle().strip());
        row.setDirectorId(details.directorId());
        row.setDirectorName(director);
        // 旧客户端没有备注字段，修改其他资料时保留原备注。显式提交空字符串可清空。
        if (details.remark() != null || row.getRemark() == null) {
            row.setRemark(Objects.requireNonNullElse(details.remark(), ""));
        }
    }

    private static void prepareFilter(long tenant, MethodApplicationPageReqVO filter) {
        checkTenant(tenant);
        if (filter.getCreatedFrom() != null && filter.getCreatedTo() != null
                && filter.getCreatedFrom().isAfter(filter.getCreatedTo())) {
            throw exception(PROJECT_METHOD_INVALID_REQUEST, "申请时间的开始日期不能晚于结束日期");
        }
        filter.setKeyword(filter.getKeyword() == null ? "" : filter.getKeyword().strip());
    }
}
