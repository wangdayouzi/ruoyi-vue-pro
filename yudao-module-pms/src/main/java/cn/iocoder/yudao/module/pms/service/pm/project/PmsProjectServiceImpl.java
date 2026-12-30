package cn.iocoder.yudao.module.pms.service.pm.project;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.ObjUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.pms.controller.admin.pm.project.vo.project.PmsProjectOverviewRespVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.project.vo.project.PmsProjectPageReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.project.vo.project.PmsProjectSaveReqVO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectTemplateDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemDO;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.project.PmsProjectMapper;
import cn.iocoder.yudao.module.pms.enums.pm.project.PmsProjectSceneTypeEnum;
import cn.iocoder.yudao.module.pms.enums.pm.project.PmsProjectStatusEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemStatusTypeEnum;
import cn.iocoder.yudao.module.pms.service.pm.iteration.PmsIterationService;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemService;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemServiceImpl;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemStatusService;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemWorkLogService;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.enums.permission.RoleCodeEnum;
import jakarta.annotation.Resource;
import com.google.common.annotations.VisibleForTesting;
import cn.iocoder.yudao.module.pms.controller.admin.pm.iteration.vo.PmsIterationSaveReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemSaveReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemPageReqVO;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.project.PmsProjectTemplateMapper;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.workitem.PmsWorkItemStatusMapper;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.workitem.PmsWorkItemBoardMapper;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemStatusDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemBoardDO;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.filterList;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_ADMIN_REQUIRED;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_NOT_EXISTS;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_OWNER_REQUIRED;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_STATUS_INVALID;

/**
 * PMS 项目 Service 实现类
 *
 * @author 芋道源码
 */
@Service
@Validated
public class PmsProjectServiceImpl implements PmsProjectService {

    /**
     * 项目完成趋势统计天数
     */
    private static final int TREND_DAYS = 14;
    /**
     * 项目概况展示的待办工作项数量上限
     */
    private static final int ASSIGNED_WORK_ITEM_LIMIT = 10;

    @Resource
    private PmsProjectMapper projectMapper;
    @Resource private DeptApi fieldDepartments;
    @Resource private AdminUserApi fieldUsers;
    @Resource private PmsProjectTemplateService projectTemplates;
    @Resource private ApplicationEventPublisher events;
    @Resource private PmsWorkItemStatusMapper statuses;
    @Resource private PmsWorkItemBoardMapper boards;

    @Resource
    private PmsProjectMemberService projectMemberService;
    @Resource
    private PmsProjectGroupService projectGroupService;
    @Resource
    private PmsProjectFavoriteService projectFavoriteService;
    @Resource
    private PmsProjectAnnouncementService projectAnnouncementService;
    @Resource
    private PmsIterationService iterationService;
    @Resource
    private PmsWorkItemService workItemService;
    @Resource
    private PmsWorkItemStatusService workItemStatusService;
    @Resource
    private PmsWorkItemWorkLogService workItemWorkLogService;

    @Resource
    private PermissionApi permissionApi;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createProject(PmsProjectSaveReqVO saveReqVO, Long userId) {
        // 1. 创建进行中的项目
        PmsProjectDO project = BeanUtils.toBean(saveReqVO, PmsProjectDO.class)
                .setStatus(PmsProjectStatusEnum.ACTIVE.getStatus()).setSort(0).setAccessTime(LocalDateTime.now());
        if (Boolean.TRUE.equals(project.getRestrictedTasks())) project.setOpenStatus(false);
        project.setActualStart(LocalDateTime.now());
        if (project.getRequestKey()!=null) {
            if (!project.getRequestKey().matches("[a-zA-Z0-9_-]{12,64}")) throw invalidParamException("请求编号无效");
            var existing=projectMapper.selectOne(PmsProjectDO::getCreator,userId.toString(),PmsProjectDO::getRequestKey,project.getRequestKey());
            if (existing!=null) return existing.getId();
        }
        if (saveReqVO.getTemplateId()!=null) {
            var template=projectTemplates.getProjectTemplate(saveReqVO.getTemplateId());
            if (saveReqVO.getTaskPlan()!=null && !Objects.equals(saveReqVO.getTemplateVersion(),template.getVersionNo()))
                throw invalidParamException("项目模板已更新，请重新选择模板并核对任务");
            project.setFieldSchema(template.getFieldSchema()).setTemplateSnapshot(
                    JsonUtils.toJsonString(template));
        }
        PmFields.schema(project.getFieldSchema(),null);
        project.setFieldValues(PmFields.values(project.getFieldSchema(),"project",null,null,project.getFieldValues(),"create",project.getName()));
        PmFields.validateReferences(project.getFieldSchema(),project.getFieldValues(),fieldUsers,fieldDepartments);
        projectMapper.insert(project);

        // 2.1 创建人作为项目拥有者，并初始化其他项目成员
        projectMemberService.createProjectMemberList(project.getId(), userId, saveReqVO.getMemberUserIds());
        // 2.2 初始化项目支持的工作项看板状态
        if (saveReqVO.getTemplateId() == null) {
            workItemStatusService.initProjectWorkItemStatuses(project.getId(), project.getType());
        } else {
            applyTemplate(project, saveReqVO, userId);
        }
        return project.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateProject(PmsProjectSaveReqVO saveReqVO, Long userId) {
        // 1.1 校验项目存在
        PmsProjectDO project = validateProjectExists(saveReqVO.getId());
        // 1.2 校验项目处于进行中
        validateActiveProject(project);
        // 1.3 校验当前用户可以管理项目
        validateProjectManagerPermission(saveReqVO.getId(), userId);

        // 2. 更新项目基本信息
        PmsProjectDO updateObj = BeanUtils.toBean(saveReqVO, PmsProjectDO.class)
                .setType(null).setRequestKey(null);
        projectMemberService.lockActiveProject(project.getId());
        if (updateObj.getFieldSchema()!=null) PmFields.schema(updateObj.getFieldSchema(),project.getFieldSchema());
        String schema=updateObj.getFieldSchema()==null ? project.getFieldSchema() : updateObj.getFieldSchema();
        updateObj.setFieldValues(PmFields.values(schema,"project",null,project.getFieldValues(),updateObj.getFieldValues(),"edit",project.getName()));
        if (Boolean.TRUE.equals(updateObj.getRestrictedTasks()) || (updateObj.getRestrictedTasks() == null
                && Boolean.TRUE.equals(project.getRestrictedTasks()))) updateObj.setOpenStatus(false);
        if (!Objects.equals(schema,project.getFieldSchema()) ||
                !Objects.equals(project.getFieldValues(),updateObj.getFieldValues())) {
            events.publishEvent(new PmsWorkItemServiceImpl.Change(
                    project.getId(),null,userId,"fields",null,project.getFieldSchema()+" "+project.getFieldValues()
                    +" → "+schema+" "+updateObj.getFieldValues()));
        }
        PmFields.validateReferences(schema,updateObj.getFieldValues(),fieldUsers,fieldDepartments);
        projectMapper.updateById(updateObj);
    }

    @Override
    public PmsProjectDO getProject(Long id) {
        return projectMapper.selectById(id);
    }

    @Override
    public PmsProjectDO getProjectForUpdate(Long id) {
        return projectMapper.selectOneForUpdate(PmsProjectDO::getId, id);
    }

    @Override
    public PmsProjectDO getProjectAndUpdateVisitTime(Long id, Long userId) {
        // 1. 校验当前用户可以查看项目
        PmsProjectDO project = projectMemberService.validateProjectReadable(id, userId);

        // 2. 记录最近访问时间
        LocalDateTime accessTime = LocalDateTime.now();
        projectMapper.updateById(new PmsProjectDO().setId(id).setAccessTime(accessTime));
        project.setAccessTime(accessTime);
        return project;
    }

    @Override
    public PageResult<PmsProjectDO> getProjectPage(PmsProjectPageReqVO pageReqVO, Long userId) {
        List<Long> projectIds;
        boolean includeOpenProject = false;
        boolean includeAllProject = false;

        // 1. 按项目状态和列表场景确定可查询的项目范围
        if (ObjUtil.notEqual(PmsProjectStatusEnum.ACTIVE.getStatus(), pageReqVO.getStatus())) {
            projectIds = projectMemberService.getManagedProjectIdListByUserId(userId);
        } else if (PmsProjectSceneTypeEnum.ALL.getType().equals(pageReqVO.getSceneType())) {
            projectIds = projectMemberService.getProjectIdListByUserId(userId);
            includeOpenProject = true;
            includeAllProject = permissionApi.hasAnyRoles(userId, RoleCodeEnum.SUPER_ADMIN.getCode());
        } else if (PmsProjectSceneTypeEnum.MANAGED.getType().equals(pageReqVO.getSceneType())) {
            projectIds = projectMemberService.getManagedProjectIdListByUserId(userId);
        } else {
            projectIds = projectGroupService.filterProjectIdListByGroupId(pageReqVO.getGroupId(), userId,
                    projectMemberService.getProjectIdListByUserId(userId));
        }
        if (!includeOpenProject && CollUtil.isEmpty(projectIds)) {
            return PageResult.empty();
        }

        // 2. 查询项目分页
        return projectMapper.selectPage(pageReqVO, projectIds, includeOpenProject, includeAllProject);
    }

    @Override
    public List<PmsProjectDO> getFavoriteProjectList(Long userId) {
        // 1. 查询当前用户参与且已星标的项目编号
        List<Long> favoriteProjectIds = projectFavoriteService.getFavoriteProjectIdListByUserId(userId);
        List<Long> memberProjectIds = projectMemberService.getProjectIdListByUserId(userId);
        List<Long> readableFavoriteProjectIds = filterList(favoriteProjectIds, memberProjectIds::contains);
        if (CollUtil.isEmpty(readableFavoriteProjectIds)) {
            return Collections.emptyList();
        }
        // 2. 查询进行中的星标项目列表
        return projectMapper.selectListByIdsAndStatus(readableFavoriteProjectIds, PmsProjectStatusEnum.ACTIVE.getStatus());
    }

    @Override
    public List<PmsProjectDO> getProjectList(Collection<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return projectMapper.selectByIds(ids);
    }

    @Override
    public PmsProjectOverviewRespVO getProjectOverview(Long id, Long userId) {
        // 1.1 校验项目可访问
        projectMemberService.validateProjectReadable(id, userId);
        // 1.2 查询项目内生命周期正常的工作项
        List<PmsWorkItemDO> workItems = workItemService.getWorkItemList(new PmsWorkItemPageReqVO().setProjectId(id).setLeavesOnly(true), userId);
        var parents = workItems.stream().map(PmsWorkItemDO::getParentId).collect(Collectors.toSet());
        var leaves = workItems.stream().filter(it -> !parents.contains(it.getId())).toList();

        // 2. 统计工作项状态和类型
        long pendingCount = 0L;
        long processingCount = 0L;
        long completedCount = 0L;
        Map<Integer, Long> typeCountMap = new LinkedHashMap<>();
        for (PmsWorkItemDO workItem : leaves) {
            typeCountMap.put(workItem.getType(), typeCountMap.getOrDefault(workItem.getType(), 0L) + 1);
            if (PmsWorkItemStatusTypeEnum.PENDING.getType().equals(workItem.getStatus())) {
                pendingCount++;
            } else if (PmsWorkItemStatusTypeEnum.PROCESSING.getType().equals(workItem.getStatus())) {
                processingCount++;
            } else if (PmsWorkItemStatusTypeEnum.COMPLETED.getType().equals(workItem.getStatus())) {
                completedCount++;
            }
        }

        // 3. 统计近十四日完成趋势
        LocalDate beginDate = LocalDate.now().minusDays(TREND_DAYS - 1L);
        Map<LocalDate, Long> completedCountMap = new LinkedHashMap<>();
        for (int index = 0; index < TREND_DAYS; index++) {
            completedCountMap.put(beginDate.plusDays(index), 0L);
        }
        for (PmsWorkItemDO workItem : leaves) {
            if (PmsWorkItemStatusTypeEnum.COMPLETED.getType().equals(workItem.getStatus())
                    && workItem.getCompletedAt() != null
                    && !workItem.getCompletedAt().toLocalDate().isBefore(beginDate)) {
                LocalDate completedDate = workItem.getCompletedAt().toLocalDate();
                completedCountMap.computeIfPresent(completedDate, (date, count) -> count + 1);
            }
        }
        List<PmsProjectOverviewRespVO.TrendPoint> completedTrends = new ArrayList<>();
        completedCountMap.forEach((date, count) -> completedTrends.add(
                new PmsProjectOverviewRespVO.TrendPoint().setDate(date.toString()).setCount(count)));

        // 4. 查询分配给当前用户的未完成工作项
        List<PmsWorkItemDO> assignedWorkItems = new ArrayList<>();
        for (PmsWorkItemDO workItem : leaves) {
            if (userId.equals(workItem.getAssigneeUserId())
                    && ObjUtil.notEqual(PmsWorkItemStatusTypeEnum.COMPLETED.getType(), workItem.getStatus())) {
                assignedWorkItems.add(workItem);
            }
        }
        assignedWorkItems.sort(Comparator.comparing(PmsWorkItemDO::getEndTime,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(PmsWorkItemDO::getId));
        if (assignedWorkItems.size() > ASSIGNED_WORK_ITEM_LIMIT) {
            assignedWorkItems = assignedWorkItems.subList(0, ASSIGNED_WORK_ITEM_LIMIT);
        }
        List<PmsProjectOverviewRespVO.AssignedWorkItem> assignedWorkItemVOs = new ArrayList<>();
        for (PmsWorkItemDO workItem : assignedWorkItems) {
            assignedWorkItemVOs.add(new PmsProjectOverviewRespVO.AssignedWorkItem().setId(workItem.getId())
                    .setSerialNumber(workItem.getSerialNumber()).setType(workItem.getType())
                    .setName(workItem.getName()).setStatus(workItem.getStatus()).setEndTime(workItem.getEndTime())
                    .setProgress(workItem.getProgress()));
        }

        // 5. 组装项目概况
        return new PmsProjectOverviewRespVO().setTotalCount((long) leaves.size())
                .setReviewCount(leaves.stream().filter(i -> i.getSubmittedBy()!=null).count())
                .setOverdueCount(leaves.stream().filter(i -> i.getStatus() != 3 && i.getEndTime() != null
                        && i.getEndTime().isBefore(LocalDateTime.now())).count())
                .setPendingCount(pendingCount).setProcessingCount(processingCount)
                .setCompletedCount(completedCount).setTypeCountMap(typeCountMap)
                .setCompletedTrends(completedTrends).setAssignedWorkItems(assignedWorkItemVOs);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void archiveProject(Long id, Long userId) {
        // 1.1 校验项目存在
        PmsProjectDO project = validateProjectExists(id);
        // 1.2 校验项目处于进行中
        validateActiveProject(project);
        // 1.3 校验当前用户可以管理项目
        validateProjectManagerPermission(id, userId);

        // 2. 归档项目，并清除个人项目分组和星标关系
        int updateCount = projectMapper.updateStatusAndArchiveTimeByIdAndStatus(id, PmsProjectStatusEnum.ACTIVE.getStatus(),
                PmsProjectStatusEnum.ARCHIVED.getStatus(), LocalDateTime.now());
        if (updateCount == 0) {
            throw exception(PROJECT_STATUS_INVALID);
        }
        projectGroupService.deleteProjectGroupRelationListByProjectId(id);
        projectFavoriteService.deleteProjectFavoriteListByProjectId(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recycleProject(Long id, Long userId) {
        // 1.1 校验项目存在
        PmsProjectDO project = validateProjectExists(id);
        // 1.2 校验项目处于进行中
        validateActiveProject(project);
        // 1.3 校验当前用户可以管理项目
        validateProjectManagerPermission(id, userId);

        // 2. 将项目移入回收站，并清除个人项目分组和星标关系
        int updateCount = projectMapper.updateStatusAndRecycleTimeByIdAndStatus(id, PmsProjectStatusEnum.ACTIVE.getStatus(),
                PmsProjectStatusEnum.RECYCLED.getStatus(), LocalDateTime.now());
        if (updateCount == 0) {
            throw exception(PROJECT_STATUS_INVALID);
        }
        projectGroupService.deleteProjectGroupRelationListByProjectId(id);
        projectFavoriteService.deleteProjectFavoriteListByProjectId(id);
    }

    @Override
    public void restoreProject(Long id, Long userId) {
        // 1.1 校验项目存在
        PmsProjectDO project = validateProjectExists(id);
        // 1.2 校验项目已归档或位于回收站
        if (PmsProjectStatusEnum.ACTIVE.getStatus().equals(project.getStatus())) {
            throw exception(PROJECT_STATUS_INVALID);
        }
        // 1.3 校验当前用户可以管理项目
        validateProjectManagerPermission(id, userId);

        // 2. 恢复为进行中的项目，并清空生命周期时间
        int updateCount = projectMapper.updateRestoredById(id, PmsProjectStatusEnum.ACTIVE.getStatus());
        if (updateCount == 0) {
            throw exception(PROJECT_STATUS_INVALID);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteProjectPermanently(Long id, Long userId) {
        // 1.1 锁定项目并校验存在，与个人排序保持一致的加锁顺序（https://t.zsxq.com/V48Hl）
        PmsProjectDO project = getProjectForUpdate(id);
        if (project == null) {
            throw exception(PROJECT_NOT_EXISTS);
        }
        // 1.2 校验项目位于回收站
        if (ObjUtil.notEqual(PmsProjectStatusEnum.RECYCLED.getStatus(), project.getStatus())) {
            throw exception(PROJECT_STATUS_INVALID);
        }
        // 1.3 校验当前用户拥有项目所有者权限
        validateProjectOwnerPermission(id, userId);

        // 2. 删除项目工时、工作项、迭代、个人分组关系、成员、星标、公告和项目
        workItemWorkLogService.deleteWorkItemWorkLogListByProjectId(id);
        workItemService.deleteWorkItemListByProjectId(id);
        iterationService.deleteIterationListByProjectId(id);
        projectGroupService.deleteProjectGroupRelationListByProjectId(id);
        projectMemberService.deleteProjectMemberListByProjectId(id);
        projectFavoriteService.deleteProjectFavoriteListByProjectId(id);
        projectAnnouncementService.deleteProjectAnnouncementListByProjectId(id);
        projectMapper.deleteById(id);
    }

    /**
     * 校验当前用户可以管理项目
     *
     * @param projectId 项目编号
     * @param userId 后台用户编号
     */
    @VisibleForTesting
    void validateProjectManagerPermission(Long projectId, Long userId) {
        if (!projectMemberService.hasProjectManagerPermission(projectId, userId)) {
            throw exception(PROJECT_ADMIN_REQUIRED);
        }
    }

    /**
     * 校验当前用户拥有项目所有者权限
     *
     * @param projectId 项目编号
     * @param userId 后台用户编号
     */
    @VisibleForTesting
    void validateProjectOwnerPermission(Long projectId, Long userId) {
        if (!projectMemberService.hasProjectOwnerPermission(projectId, userId)) {
            throw exception(PROJECT_OWNER_REQUIRED);
        }
    }

    /**
     * 校验项目处于进行中
     *
     * @param project 项目
     */
    @VisibleForTesting
    void validateActiveProject(PmsProjectDO project) {
        if (ObjUtil.notEqual(PmsProjectStatusEnum.ACTIVE.getStatus(), project.getStatus())) {
            throw exception(PROJECT_STATUS_INVALID);
        }
    }

    /**
     * 校验项目存在
     *
     * @param id 项目编号
     * @return 项目
     */
    @VisibleForTesting
    PmsProjectDO validateProjectExists(Long id) {
        PmsProjectDO project = projectMapper.selectById(id);
        if (project == null) {
            throw exception(PROJECT_NOT_EXISTS);
        }
        return project;
    }


    // 计划行按父任务在前的顺序保存，parentNo 从 1 开始。角色在项目创建时解析。
    public record PlanRow(String name, String phase, String role, String reviewRole, Integer days, String fixedDate,
                          Integer parentNo, Long assignee, Long reviewer, String fieldKeys, String fieldValues, Integer priority, String description, Map<String,Long> handlers, Map<String,String> handlerRoles) {}

    private void applyTemplate(PmsProjectDO project, PmsProjectSaveReqVO req, Long uid) {
        var template = JsonUtils.parseObject(project.getTemplateSnapshot(),PmsProjectTemplateDO.class);
        if (template == null || template.getStatus() != 0 || !template.getItemTypes().contains(3))
            throw invalidParamException("请选择已启用的任务模板");
        Long pid = project.getId();
        Map<String, String> names = new LinkedHashMap<>();
        for (var board : template.getBoards()) {
            if (board.getWorkItemType() != 3) continue;
            names.put(board.getCode(), board.getName());
            boards.insert(new PmsWorkItemBoardDO().setProjectId(pid).setName(board.getName())
                    .setSort(board.getSort()).setWorkItemType(3));
        }
        List<String> perTask=new ArrayList<>();
        for (var status : template.getStatuses()) {
            if (status.getWorkItemType() != 3) continue;
            String mode=null;
            Long handler=null;
            if(Boolean.TRUE.equals(status.getReview())) {
                if(status.getHandlerRole()!=null && !status.getHandlerRole().isBlank()) {
                    mode="PROJECT";
                    handler=req.getStatusHandlers()==null?null:req.getStatusHandlers().get(status.getCode());
                    if(handler==null) throw invalidParamException("请指定「"+status.getName()+"」的处理人");
                    projectMemberService.requireWritableMember(pid,handler);
                } else {
                    mode="TASK";
                    perTask.add(status.getCode());
                }
            }
            statuses.insert(new PmsWorkItemStatusDO().setProjectId(pid).setName(status.getName())
                    .setWorkItemType(3).setStatusType(status.getStatusType()).setSort(status.getSort())
                    .setHandlerMode(mode).setHandlerUserId(handler)
                    .setColor(status.getColor()).setFlowKey(status.getCode()).setAllowedNext(status.getAllowedNext())
                    .setDefaultStatus(status.getDefaultStatus()).setBoardName(names.get(status.getBoardCode())));
        }
        String plan = req.getTaskPlan() == null ? template.getTaskPlan() : req.getTaskPlan();
        List<PlanRow> rows = PmsProjectTemplateServiceImpl.validatePlan(plan, false);
        if (project.getStartTime() == null && rows.stream().anyMatch(row -> row.days() != null && row.fixedDate()==null)) throw invalidParamException("相对日期需要项目起算日");
        LocalDate start = project.getStartTime() == null ? LocalDate.now() : project.getStartTime().toLocalDate();
        var snapshot = new PmsProjectDO().setId(pid).setPlanSnapshot(plan);

        projectMapper.updateById(snapshot);
        Map<String,Long> phases = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<Long> ids = new ArrayList<>();
        for (PlanRow row : rows) {
            if (row.reviewRole() != null && !row.reviewRole().isBlank() && row.reviewer() == null)
                throw invalidParamException("请为处理角色选择成员");
            Map<String,Long> handlers=new LinkedHashMap<>();
            if(row.handlers()!=null) handlers.putAll(row.handlers());
            if(row.reviewer()!=null && !perTask.isEmpty()) handlers.putIfAbsent(perTask.get(0),row.reviewer());
            if(row.handlerRoles()!=null && !handlers.keySet().containsAll(row.handlerRoles().keySet()))
                throw invalidParamException("请补充「"+row.name()+"」的状态处理人");
            Long phaseId = row.phase() == null || row.phase().isBlank() ? null :
                    phases.computeIfAbsent(row.phase().trim(), phase -> iterationService.createIteration(
                            new PmsIterationSaveReqVO().setProjectId(pid).setName(phase), uid));

            ids.add(workItemService.createWorkItem(new PmsWorkItemSaveReqVO().setProjectId(pid).setType(3)
                    .setPriority(row.priority()==null ? 2 : row.priority()).setDescription(row.description())
                    .setFieldKeys(row.fieldKeys()).setFieldValues(row.fieldValues()).setProgress(0).setName(row.name()).setIterationId(phaseId)
                    .setParentId(row.parentNo() == null ? null : ids.get(row.parentNo() - 1))
                    .setAssigneeUserId(row.assignee()).setTaskHandlers(PmHandlers.encode(handlers))
                    .setEndTime(row.fixedDate()!=null ? LocalDate.parse(row.fixedDate()).atTime(17,0) :
                            row.days() == null ? null : start.plusDays(row.days()).atTime(17, 0)), uid));
        }
    }
}
