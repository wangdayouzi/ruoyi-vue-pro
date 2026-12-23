package cn.iocoder.yudao.module.pms.service.pm.project;

import cn.hutool.core.util.ObjUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.pms.controller.admin.pm.project.vo.template.PmsProjectTemplatePageReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.project.vo.template.PmsProjectTemplateSaveReqVO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectTemplateDO;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.project.PmsProjectTemplateMapper;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemTypeEnum;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertList;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_TEMPLATE_CONFIG_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_TEMPLATE_NAME_DUPLICATE;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_TEMPLATE_NOT_EXISTS;

/**
 * PMS 项目模板 Service 实现类
 *
 * @author 芋道源码
 */
@Service
@Validated
public class PmsProjectTemplateServiceImpl implements PmsProjectTemplateService {

    @Resource
    private PmsProjectTemplateMapper projectTemplateMapper;
    @Resource private cn.iocoder.yudao.module.system.api.permission.PermissionApi permissions;
    @Resource private cn.iocoder.yudao.module.system.api.user.AdminUserApi users;

    private Long scope() {
        Long uid = cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId();
        if (uid==null || permissions.hasAnyRoles(uid,"super_admin","tenant_admin")) return null;
        var user=users.getUser(uid);
        return user==null || user.getDeptId()==null ? -1L : user.getDeptId();
    }
    private boolean maintenance() {
        Long uid = cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId();
        return uid==null || permissions.hasAnyPermissions(uid,"pms:pm:project-template:update","pms:pm:project-template:create");
    }
    private void writable(Long department) {
        Long scope=scope();
        if (scope!=null && (!scope.equals(department) || scope<1))
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,"只能维护本部门的模板");
    }

    @Override
    public Long createProjectTemplate(PmsProjectTemplateSaveReqVO createReqVO) {
        // 1. 校验模板名称和协作配置
        validateProjectTemplateNameUnique(createReqVO.getName(), createReqVO.getProjectType(), null);
        validateProjectTemplateConfig(createReqVO);

        // 2. 创建项目模板
        PmsProjectTemplateDO template = buildProjectTemplateDO(createReqVO);
        projectTemplateMapper.insert(template);
        return template.getId();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void updateProjectTemplate(PmsProjectTemplateSaveReqVO updateReqVO) {
        // 1. 校验模板存在、名称和协作配置
        writable(validateProjectTemplateExists(updateReqVO.getId()).getDepartmentId());
        validateProjectTemplateNameUnique(updateReqVO.getName(), updateReqVO.getProjectType(), updateReqVO.getId());
        validateProjectTemplateConfig(updateReqVO);

        // 2. 更新项目模板
        var old=projectTemplateMapper.selectOneForUpdate(PmsProjectTemplateDO::getId,updateReqVO.getId());
        projectTemplateMapper.updateById(buildProjectTemplateDO(updateReqVO).setVersionNo(old.getVersionNo()==null?2:old.getVersionNo()+1));
    }

    @Override
    public void deleteProjectTemplate(Long id) {
        // 1. 校验模板存在
        writable(validateProjectTemplateExists(id).getDepartmentId());

        // 2. 删除项目模板
        projectTemplateMapper.deleteById(id);
    }

    @Override
    public PmsProjectTemplateDO getProjectTemplate(Long id) {
        var row = validateProjectTemplateExists(id);
        Long scope = scope();
        if (scope!=null && row.getDepartmentId()!=null && !scope.equals(row.getDepartmentId())
                || row.getStatus()!=0 && !maintenance()) throw exception(PROJECT_TEMPLATE_NOT_EXISTS);
        return row;
    }

    @Override
    public PageResult<PmsProjectTemplateDO> getProjectTemplatePage(PmsProjectTemplatePageReqVO pageReqVO) {
        return projectTemplateMapper.selectPage(pageReqVO,scope(),maintenance());
    }

    /**
     * 构建项目模板 DO
     *
     * <p>顶层字段使用 BeanUtils 复制，嵌套状态和看板项分别转换为 DO 内部类型后持久化。</p>
     *
     * @param saveReqVO 保存信息
     * @return 项目模板 DO
     */
    private PmsProjectTemplateDO buildProjectTemplateDO(PmsProjectTemplateSaveReqVO saveReqVO) {
        return BeanUtils.toBean(saveReqVO, PmsProjectTemplateDO.class)
                .setStatuses(convertList(saveReqVO.getStatuses(), status ->
                        BeanUtils.toBean(status, PmsProjectTemplateDO.StatusTemplate.class)))
                .setBoards(convertList(saveReqVO.getBoards(), board ->
                        BeanUtils.toBean(board, PmsProjectTemplateDO.BoardTemplate.class)));
    }

    /**
     * 校验项目模板存在
     *
     * @param id 模板编号
     * @return 项目模板
     */
    private PmsProjectTemplateDO validateProjectTemplateExists(Long id) {
        PmsProjectTemplateDO template = projectTemplateMapper.selectById(id);
        if (template == null) {
            throw exception(PROJECT_TEMPLATE_NOT_EXISTS);
        }
        return template;
    }

    /**
     * 校验同一项目类型下的模板名称唯一
     *
     * @param name 模板名称
     * @param projectType 项目类型
     * @param id 排除的模板编号
     */
    private void validateProjectTemplateNameUnique(String name, Integer projectType, Long id) {
        PmsProjectTemplateDO template = projectTemplateMapper
                .selectByNameAndProjectType(name, projectType);
        if (template == null) {
            return;
        }
        if (id == null) {
            throw exception(PROJECT_TEMPLATE_NAME_DUPLICATE);
        }
        if (ObjUtil.notEqual(template.getId(), id)) {
            throw exception(PROJECT_TEMPLATE_NAME_DUPLICATE);
        }
    }

    /**
     * 校验工作项类型、状态和看板列之间的模板关系
     *
     * @param saveReqVO 保存信息
     */
    private void validateProjectTemplateConfig(PmsProjectTemplateSaveReqVO saveReqVO) {
        writable(saveReqVO.getDepartmentId());
        String suggestions = saveReqVO.getNoticeSuggestions();
        if (suggestions != null && !suggestions.isEmpty()) {
            var allowed = java.util.Set.of("assign", "transfer", "handover", "review", "returned",
                    "deadline", "due", "late", "mention", "state");
            var keys = java.util.Arrays.asList(suggestions.split(",", -1));
            if (!allowed.containsAll(keys) || keys.stream().distinct().count() != keys.size()) {
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "通知建议含未知或重复事件");
            }
        }
        var fields=PmFields.schema(saveReqVO.getFieldSchema(),null);
        var plan=validatePlan(saveReqVO.getTaskPlan(), true);
        for (var row:plan) {
            if(row.handlerRoles()!=null) for(var role:row.handlerRoles().entrySet()) {
                if(role.getValue()==null || role.getValue().isBlank() || role.getValue().length()>50 ||
                        saveReqVO.getStatuses().stream().noneMatch(s->s.getCode().equals(role.getKey()) && Boolean.TRUE.equals(s.getReview()) && s.getHandlerRole()==null))
                    throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,"请检查任务「"+row.name()+"」的处理角色");
            }
            if (row.fieldKeys()==null) continue;
            var keys=cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseArray(row.fieldKeys(),String.class);
            if (keys==null || keys.stream().anyMatch(k->!fields.containsKey(k) || !fields.get(k).selectedOnly()))
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,row.name()+" 包含不可用的指定字段");
        }
        Set<Integer> itemTypes = new HashSet<>(saveReqVO.getItemTypes());
        if (itemTypes.size() != saveReqVO.getItemTypes().size()
                || itemTypes.stream().anyMatch(type -> PmsWorkItemTypeEnum.valueOf(type) == null)) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "工作项类型存在重复或无效值");
        }

        // 1. 校验状态编码唯一，并且每种工作项只有一个初始状态
        Set<String> statusCodes = new HashSet<>();
        Map<Integer, Integer> defaultStatusCountMap = new HashMap<>();
        for (PmsProjectTemplateSaveReqVO.StatusTemplate status : saveReqVO.getStatuses()) {
            if (status.getHandlerRole()!=null && (!Boolean.TRUE.equals(status.getReview()) || status.getHandlerRole().isBlank() || status.getHandlerRole().length()>50))
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,"请填写有效的状态处理角色");
            if (!itemTypes.contains(status.getWorkItemType()) || !statusCodes.add(status.getCode())) {
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "状态类型不属于模板或状态编码重复");
            }
            if (Boolean.TRUE.equals(status.getDefaultStatus())) {
                defaultStatusCountMap.merge(status.getWorkItemType(), 1, Integer::sum);
            }
        }
        if (itemTypes.stream().anyMatch(type -> ObjUtil.notEqual(defaultStatusCountMap.get(type), 1))) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "每种工作项必须且只能配置一个初始状态");
        }

        // 2. 校验看板列编码唯一，且看板列只关联同类型的有效状态
        Set<String> boardCodes = new HashSet<>();
        if (itemTypes.contains(3)) PmFlow.validate(saveReqVO.getStatuses().stream().filter(s -> s.getWorkItemType()==3)
                .map(s -> new PmFlow(null,s.getCode(),s.getName(),s.getColor(),s.getStatusType(),s.getDefaultStatus(),
                        s.getAllowedNext(),null,null,Boolean.TRUE.equals(s.getReview()))).toList());
        Map<String, PmsProjectTemplateSaveReqVO.StatusTemplate> statusMap = new HashMap<>();
        Map<String, String> statusBoardCodeMap = new HashMap<>();
        saveReqVO.getStatuses().forEach(status -> statusMap.put(status.getCode(), status));
        for (PmsProjectTemplateSaveReqVO.BoardTemplate board : saveReqVO.getBoards()) {
            if (!itemTypes.contains(board.getWorkItemType()) || !boardCodes.add(board.getCode())
                    || new HashSet<>(board.getStatusCodes()).size() != board.getStatusCodes().size()) {
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "看板列类型无效、编码重复或关联状态重复");
            }
            for (String statusCode : board.getStatusCodes()) {
                PmsProjectTemplateSaveReqVO.StatusTemplate status = statusMap.get(statusCode);
                if (status == null || ObjUtil.notEqual(status.getWorkItemType(), board.getWorkItemType())
                        || ObjUtil.notEqual(status.getBoardCode(), board.getCode())
                        || statusBoardCodeMap.putIfAbsent(statusCode, board.getCode()) != null) {
                    throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "看板列与状态的类型或编码关系不一致");
                }
            }
        }

        // 3. 校验每个状态都归属且只归属一个已配置的看板列
        if (saveReqVO.getStatuses().stream().anyMatch(status -> !boardCodes.contains(status.getBoardCode())
                || ObjUtil.notEqual(statusBoardCodeMap.get(status.getCode()), status.getBoardCode()))) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "状态没有关联看板列或关联了多个看板列");
        }
    }


    static List<PmsProjectServiceImpl.PlanRow> validatePlan(String plan, boolean template) {
        if (plan == null || plan.isBlank() || plan.length() > 200000) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "请填写任务计划，最多 20 万字符");
        }
        List<PmsProjectServiceImpl.PlanRow> rows;
        try {
            rows = cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseArray(plan, PmsProjectServiceImpl.PlanRow.class);
        } catch (RuntimeException e) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "任务计划格式错误");
        }
        if (rows == null || rows.size() > 500) {
            throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "任务计划最多包含 500 条任务");
        }
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (row == null || row.name() == null || row.name().isBlank() || row.name().length() > 100
                    || row.priority()!=null && (row.priority()<0 || row.priority()>3)
                    || row.description()!=null && row.description().length()>5000
                    || row.phase() != null && (row.phase().length() > 100 || "未分类".equals(row.phase().strip()))
                    || row.role() != null && row.role().length() > 50
                    || row.reviewRole() != null && row.reviewRole().length() > 50
                    || row.days() != null && (row.days() < 0 || row.days() > 36500)
                    || row.parentNo() != null && (row.parentNo() < 1 || row.parentNo() > i
                        || rows.get(row.parentNo() - 1).parentNo() != null)) {
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "第 " + (i + 1) + " 行的名称、分类、角色、层级或截止日期无效");
            }
            if (row.fixedDate()!=null) {
                try {
                    if (template || row.fixedDate().length()!=10) throw new IllegalArgumentException();
                    java.time.LocalDate.parse(row.fixedDate());
                } catch (RuntimeException ex) {
                    throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,"第 "+(i+1)+" 行的固定日期无效");
                }
            }
            if (row.parentNo()!=null) {
                var parent=rows.get(row.parentNo()-1);
                if (parent.reviewer()!=null || parent.handlerRoles()!=null && !parent.handlerRoles().isEmpty() || parent.handlers()!=null && !parent.handlers().isEmpty() ||
                        parent.reviewRole()!=null && !parent.reviewRole().isBlank())
                    throw exception(PROJECT_TEMPLATE_CONFIG_INVALID,"请把主任务的处理角色移到子任务");
            }
            if (template && (row.handlers()!=null && !row.handlers().isEmpty() || row.assignee() != null || row.reviewer() != null || row.fieldValues()!=null)) {
                throw exception(PROJECT_TEMPLATE_CONFIG_INVALID, "模板只能记录角色，不能保存具体人员");
            }
        }
        return rows;
    }
}
