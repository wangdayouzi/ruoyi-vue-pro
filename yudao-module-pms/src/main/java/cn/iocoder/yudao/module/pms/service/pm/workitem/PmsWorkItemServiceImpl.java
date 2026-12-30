package cn.iocoder.yudao.module.pms.service.pm.workitem;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.workitem.PmsWorkItemStatusMapper;
import cn.iocoder.yudao.module.pms.service.pm.project.PmFields;
import cn.iocoder.yudao.module.pms.service.pm.project.PmHandlers;
import cn.hutool.core.collection.CollUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.ObjUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.common.util.object.PageUtils;
import cn.iocoder.yudao.framework.common.util.validation.ValidationUtils;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workbench.vo.PmsWorkbenchPageReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.status.PmsWorkItemStatusRespVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.status.PmsWorkItemStatusUpdateReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemBoardReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemBoardRespVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemImportExcelVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemImportRespVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemIterationUpdateReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemNameUpdateReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemPageReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemPlanningSortReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemRespVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemSaveReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemSortReqVO;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.worklog.PmsWorkItemWorkLogSaveReqVO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.iteration.PmsIterationDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemBoardDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemLabelDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemMemberDO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.workitem.PmsWorkItemStatusDO;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.workitem.PmsWorkItemMapper;
import cn.iocoder.yudao.module.pms.dal.mysql.pm.workitem.PmsWorkItemMemberMapper;
import cn.iocoder.yudao.module.pms.enums.pm.project.PmsProjectStatusEnum;
import cn.iocoder.yudao.module.pms.enums.pm.project.PmsProjectTypeEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemActivityContentEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemLifecycleStatusEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemPriorityEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemStatusTypeEnum;
import cn.iocoder.yudao.module.pms.enums.pm.workitem.PmsWorkItemTypeEnum;
import cn.iocoder.yudao.module.pms.service.pm.iteration.PmsIterationService;
import cn.iocoder.yudao.module.pms.service.pm.project.PmsProjectMemberService;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.notify.NotifyMessageSendApi;
import cn.iocoder.yudao.module.system.api.notify.dto.NotifySendSingleToUserReqDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Maps;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertList;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertMap;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertMultiMap;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertSet;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.PROJECT_STATUS_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_DEFECT_TYPE_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_DELETE_STATUS_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_ITERATION_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_LIFECYCLE_STATUS_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_NOT_EXISTS;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_PARENT_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_RELATED_REQUIREMENT_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_SORT_INVALID;
import static cn.iocoder.yudao.module.pms.enums.ErrorCodeConstants.WORK_ITEM_TYPE_INVALID;
import static cn.iocoder.yudao.module.pms.enums.MessageTemplateConstants.WORK_ITEM_ASSIGNED;

/**
 * PMS 工作项 Service 实现类
 *
 * @author 芋道源码
 */
@Service
@Validated
@Slf4j
public class PmsWorkItemServiceImpl implements PmsWorkItemService {

    @Resource
    private PmsWorkItemStatusMapper statusMapper;
    @Resource
    private ApplicationEventPublisher events;
    @Resource
    private PmsWorkItemBoardService boardService;


    @Resource
    private PmsWorkItemMapper workItemMapper;
    @Resource
    private PmsWorkItemMemberMapper workItemMemberMapper;

    @Lazy // 延迟加载，避免循环依赖
    @Resource
    private PmsWorkItemCommentService workItemCommentService;
    @Lazy // 延迟加载，避免循环依赖
    @Resource
    private PmsWorkItemWorkLogService workItemWorkLogService;
    @Resource
    private PmsWorkItemUserSortService workItemUserSortService;
    @Resource
    private PmsProjectMemberService projectMemberService;
    @Resource
    private PmsIterationService iterationService;
    @Lazy // 延迟加载，避免循环依赖
    @Resource
    private PmsWorkItemStatusService workItemStatusService;
    @Resource
    private PmsWorkItemLabelService workItemLabelService;
    @Lazy // 延迟加载，避免循环依赖
    @Resource
    private PmsWorkItemActivityService workItemActivityService;

    @Resource
    private NotifyMessageSendApi notifyMessageSendApi;
    @Resource
    private AdminUserApi adminUserApi;
    @Resource private DeptApi fieldDepartments;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createWorkItem(PmsWorkItemSaveReqVO saveReqVO, Long userId) {
        // 1.1 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(saveReqVO.getProjectId(), userId);
        // 1.2 校验项目处于进行中
        validateActiveProject(project);
        // 1.3 校验工作项类型可用
        validateWorkItemType(project, saveReqVO.getType());
        lockProject(project);
        // 1.4 校验工作项关联关系
        validateWorkItemRelations(null, project, saveReqVO.getType(), saveReqVO, userId);
        // 1.5 校验工作项参与人
        validateWorkItemMembers(project.getId(), saveReqVO, userId);
        // 1.6 校验工作项标签
        workItemLabelService.validateWorkItemLabelList(saveReqVO.getLabelIds());

        prepareOptions(saveReqVO, project, null, userId);
        // 2. 创建工作项，生命周期初始状态由后端控制
        PmsWorkItemStatusDO defaultStatus = workItemStatusService
                .getDefaultWorkItemStatus(project.getId(), saveReqVO.getType());
        if (saveReqVO.getInitialStatusId() != null) {
            defaultStatus = workItemStatusService.validateWorkItemStatus(
                    saveReqVO.getInitialStatusId(), project.getId(), saveReqVO.getType());
        }
        if (defaultStatus.getHandlerMode()!=null || defaultStatus.getStatusType()==3) {
            throw invalidParamException("请从待处理或进行中开始");
        }
        Integer maxSerialNumber = workItemMapper.selectMaxSerialNumberByProjectId(project.getId());
        Integer maxSort = workItemMapper.selectMaxSortByStatusId(defaultStatus.getId());
        PmsWorkItemDO workItem = BeanUtils.toBean(saveReqVO, PmsWorkItemDO.class)
                .setName(saveReqVO.getName().trim())
                .setSerialNumber(maxSerialNumber == null ? 1 : maxSerialNumber + 1)
                .setStatusId(defaultStatus.getId()).setStatus(defaultStatus.getStatusType())
                .setLifecycleStatus(PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus())
                .setSort(maxSort == null ? 1 : maxSort + 1);
        workItem.setRevision(0L).setProgress(0).setOriginalEndTime(workItem.getEndTime());
        if (workItem.getStatus() == 3) workItem.setCompletedAt(LocalDateTime.now()).setProgress(100);
        workItem.setFieldValues(PmFields.values(project.getFieldSchema(),"task",workItem.getFieldKeys(),null,
                PmFields.mergeInput(project.getFieldSchema(),null,workItem.getFieldValues(),
                        projectMemberService.hasProjectManagerPermission(project.getId(),userId)),"create",workItem.getName()));
        if (workItem.getStatus()==3) PmFields.values(project.getFieldSchema(),"task",workItem.getFieldKeys(),
                workItem.getFieldValues(),null,"done",workItem.getName());
        PmFields.validateReferences(project.getFieldSchema(),workItem.getFieldValues(),adminUserApi,fieldDepartments);
        workItemMapper.insert(workItem);
        refreshParent(workItem.getParentId(),userId);
        publish(workItem, userId, "assign", workItem.getAssigneeUserId(), null);

        // 3.1 保存工作项参与人
        saveWorkItemMembers(workItem.getId(), project.getId(), getMemberUserIds(saveReqVO, userId));
        // 3.2 记录工作项创建动态
        workItemActivityService.createWorkItemActivity(
                project.getId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_CREATED);

        // 4.1 创建内联子工作项，沿用父项类型和阶段，子项从默认状态开始
        List<String> childWorkItemNames = saveReqVO.getChildWorkItemNames();
        if (CollUtil.isNotEmpty(childWorkItemNames)) {
            for (String childWorkItemName : childWorkItemNames) {
                PmsWorkItemSaveReqVO childSaveReqVO = new PmsWorkItemSaveReqVO().setProjectId(project.getId())
                        .setType(workItem.getType()).setName(childWorkItemName)
                        .setPriority(PmsWorkItemPriorityEnum.MEDIUM.getPriority()).setProgress(0)
                        .setIterationId(workItem.getIterationId()).setParentId(workItem.getId());
                createWorkItem(childSaveReqVO,userId);
            }
        }
        // 4.2 创建时登记工时
        if (saveReqVO.getActualHours() != null) {
            workItemWorkLogService.createWorkItemWorkLog(new PmsWorkItemWorkLogSaveReqVO()
                    .setWorkItemId(workItem.getId()).setActualHours(saveReqVO.getActualHours())
                    .setRemainingHours(saveReqVO.getRemainingHours()), userId);
        }

        // 5. 通知工作项负责人
        sendWorkItemAssignedNotify(workItem.getAssigneeUserId(), userId, project.getId(),
                project.getName(), workItem.getSerialNumber(), workItem.getName());
        return workItem.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItem(PmsWorkItemSaveReqVO saveReqVO, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(saveReqVO.getId());
        // 1.2 校验工作项处于正常状态
        validateActiveWorkItem(workItem);
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockItem(project, workItem, saveReqVO.getRevision(), userId);
        prepareOptions(saveReqVO, project, workItem, userId);
        // 1.5 校验工作项关联关系
        validateWorkItemRelations(workItem.getId(), project, workItem.getType(), saveReqVO, userId);
        // 1.6 校验工作项参与人
        validateWorkItemMembers(project.getId(), saveReqVO, userId);
        // 1.7 校验工作项标签
        workItemLabelService.validateWorkItemLabelList(saveReqVO.getLabelIds());
        Set<Long> oldMemberUserIds = convertSet(workItemMemberMapper.selectListByWorkItemIds(
                Collections.singleton(workItem.getId())), PmsWorkItemMemberDO::getUserId);
        Set<Long> newMemberUserIds = getMemberUserIds(saveReqVO, userId);

        // 2. 更新工作项业务字段，不允许表单修改类型和生命周期状态
        PmsWorkItemDO updateObj = BeanUtils.toBean(saveReqVO, PmsWorkItemDO.class)
                .setProjectId(null).setType(null).setName(saveReqVO.getName().trim());
        updateObj.setReviewerId(workItem.getReviewerId()).setSubmittedBy(workItem.getSubmittedBy());
        updateObj.setRevision(workItem.getRevision() + 1);
        if (workItem.getOriginalEndTime() == null) updateObj.setOriginalEndTime(updateObj.getEndTime());
        updateObj.setProgress(workItem.getStatus()==3?100:0);
        if (updateObj.getFieldKeys()==null) updateObj.setFieldKeys(workItem.getFieldKeys());
        boolean manager=projectMemberService.hasProjectManagerPermission(project.getId(),userId);
        if (!Objects.equals(updateObj.getFieldKeys(),workItem.getFieldKeys()) && !manager)
            throw invalidParamException("仅管理员可以调整适用字段");
        updateObj.setFieldValues(PmFields.values(project.getFieldSchema(),"task",updateObj.getFieldKeys(),
                workItem.getFieldValues(),PmFields.mergeInput(project.getFieldSchema(),workItem.getFieldValues(),updateObj.getFieldValues(),manager),workItem.getStatus()==3?"done":"edit",workItem.getName()));
        if (!Objects.equals(workItem.getFieldValues(),updateObj.getFieldValues()) && !manager && !userId.equals(workItem.getReviewerId()!=null?workItem.getReviewerId():workItem.getAssigneeUserId()))
            throw invalidParamException("只有当前处理人或管理员可填写任务字段");
        if (!Objects.equals(workItem.getFieldValues(),updateObj.getFieldValues()))
            publish(workItem,userId,"fields",null,workItem.getFieldValues()+" → "+updateObj.getFieldValues());
        PmFields.validateReferences(project.getFieldSchema(),updateObj.getFieldValues(),adminUserApi,fieldDepartments);
        if (Boolean.TRUE.equals(workItem.getSummaryTask())) {
            if (updateObj.getParentId()!=null) throw invalidParamException("有子任务的主任务不能再挂到其他任务下");
            validateSummary(updateObj,project);
        }
        if (workItem.getStatus()==3 &&
                (!Objects.equals(workItem.getFieldValues(),updateObj.getFieldValues()) ||
                 !Objects.equals(workItem.getFieldKeys(),updateObj.getFieldKeys())))
            throw invalidParamException("已完成的内容需重开任务后修改");
        workItemMapper.updateForSave(updateObj);
        if (!Objects.equals(workItem.getParentId(),updateObj.getParentId())) {
            refreshParent(workItem.getParentId(),userId);
            refreshParent(updateObj.getParentId(),userId);
        }
        if (!Objects.equals(workItem.getEndTime(), updateObj.getEndTime())) {
            publish(workItem, userId, "deadline", updateObj.getAssigneeUserId(), saveReqVO.getReason());
        }

        // 3.1 重建工作项参与人关系
        workItemMemberMapper.deleteListByWorkItemId(workItem.getId());
        saveWorkItemMembers(workItem.getId(), project.getId(), newMemberUserIds);
        // 3.2 按字段记录工作项更新动态
        workItemActivityService.createWorkItemUpdateActivityList(workItem, updateObj,
                oldMemberUserIds, newMemberUserIds, userId);

        // 4. 负责人发生变化时通知新负责人
        if (ObjUtil.notEqual(workItem.getAssigneeUserId(), saveReqVO.getAssigneeUserId())) {
            publish(workItem, userId, "assign", saveReqVO.getAssigneeUserId(), null);
            publish(workItem, userId, "transfer", workItem.getAssigneeUserId(), null);
            sendWorkItemAssignedNotify(saveReqVO.getAssigneeUserId(), userId, project.getId(),
                    project.getName(), workItem.getSerialNumber(), updateObj.getName());
        }
    }

    /**
     * 发送工作项指派站内信。通知配置异常不能阻断工作项主业务
     *
     * @param receiverUserId 接收人用户编号
     * @param operatorUserId 操作人用户编号
     * @param projectId 项目编号
     * @param projectName 项目名称
     * @param serialNumber 工作项序号
     * @param workItemName 工作项名称
     */
    private void sendWorkItemAssignedNotify(Long receiverUserId, Long operatorUserId, Long projectId,
                                            String projectName, Integer serialNumber, String workItemName) {
        if (receiverUserId == null || receiverUserId.equals(operatorUserId)) {
            return;
        }
        Map<String, Object> templateParams = Maps.newHashMapWithExpectedSize(4);
        templateParams.put("projectName", projectName);
        templateParams.put("serialNumber", serialNumber);
        templateParams.put("workItemName", workItemName);
        // 工作项通知跳转到项目详情的任务页，与前端项目详情路由及 tabs 参数保持一致
        templateParams.put("route", "/pms/pm/project/detail/" + projectId + "?tabs=task");
        try {
            notifyMessageSendApi.sendSingleMessageToAdmin(new NotifySendSingleToUserReqDTO()
                    .setUserId(receiverUserId).setTemplateCode(WORK_ITEM_ASSIGNED)
                    .setTemplateParams(templateParams));
        } catch (RuntimeException ex) {
            log.warn("[sendWorkItemAssignedNotify][receiverUserId({}) templateParams({}) 发送工作项指派站内信失败]",
                    receiverUserId, templateParams, ex);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItemName(PmsWorkItemNameUpdateReqVO updateReqVO, Long userId) {
        // 1. 校验工作项可编辑
        PmsWorkItemDO workItem = getWritableWorkItem(updateReqVO.getId(), userId);
        workItem = lockItem(projectMemberService.validateProjectWritable(workItem.getProjectId(), userId), workItem, null, userId);
        if (workItem.getSubmittedBy() != null) throw invalidParamException("当前由指定人员处理，请先转回负责人");

        // 2.1 更新工作项名称
        String name = updateReqVO.getName().trim();
        workItemMapper.updateById(BeanUtils.toBean(updateReqVO, PmsWorkItemDO.class)
                .setId(workItem.getId()).setName(name).setRevision(workItem.getRevision() + 1));
        // 2.2 记录工作项名称更新动态
        workItemActivityService.createWorkItemActivity(
                workItem.getProjectId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_NAME_UPDATED,
                workItem.getName(), name);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItemStatus(PmsWorkItemStatusUpdateReqVO updateReqVO, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(updateReqVO.getId());
        // 1.2 校验工作项处于正常状态
        validateActiveWorkItem(workItem);
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockItem(project, workItem, updateReqVO.getRevision(), userId);
        if (Boolean.TRUE.equals(workItem.getSummaryTask())) throw invalidParamException("主任务状态由子任务自动汇总");
        // 1.5 校验目标状态属于当前项目和工作项类型
        PmsWorkItemStatusDO status = workItemStatusService.validateWorkItemStatus(updateReqVO.getStatusId(),
                workItem.getProjectId(), workItem.getType());

        // 2.1 更新看板状态、语义状态和显示顺序
        Integer maxSort = workItemMapper.selectMaxSortByStatusId(status.getId());
        if (Objects.equals(workItem.getStatusId(), status.getId())) return;
        if (status.getStatusType()==3 || status.getHandlerMode()!=null) {
            String stage=status.getStatusType()==3?"done":"review";
            String input=updateReqVO.getFieldValues();
            if (input!=null) {
                boolean manager=projectMemberService.hasProjectManagerPermission(project.getId(),userId);
                if (!manager && !userId.equals(workItem.getReviewerId()!=null?workItem.getReviewerId():workItem.getAssigneeUserId()))
                    throw invalidParamException("请由当前处理人补充字段");
                input=PmFields.mergeInput(project.getFieldSchema(),workItem.getFieldValues(),input,manager);
            }
            String values=PmFields.values(project.getFieldSchema(),"task",workItem.getFieldKeys(),workItem.getFieldValues(),input,stage,workItem.getName());
            if (input!=null && !Objects.equals(values,workItem.getFieldValues())) {
                PmFields.validateReferences(project.getFieldSchema(),values,adminUserApi,fieldDepartments);
                publish(workItem,userId,"fields",null,workItem.getFieldValues()+" → "+values);
                workItemMapper.updateById(new PmsWorkItemDO().setId(workItem.getId()).setFieldValues(values));
            }
        }
        var source=statusMapper.selectById(workItem.getStatusId());
        if (source!=null && source.getAllowedNext()!=null && !source.getAllowedNext().isBlank()
                && !Arrays.asList(source.getAllowedNext().split(",")).contains(status.getFlowKey())
                ) throw invalidParamException("请按项目设置的流转目标操作");
        transition(workItem, status, userId, updateReqVO.getReason(), maxSort == null ? 1 : maxSort + 1);
        // 先按拖入时的目标列校验顺序，汇总可能把主任务移入或移出同一列。
        if (updateReqVO.getOrderedIds() != null) {
            updateWorkItemListSort(new PmsWorkItemSortReqVO().setStatusId(status.getId())
                    .setWorkItemIds(updateReqVO.getOrderedIds()), userId);
        }
        refreshParent(workItem.getParentId(),userId);
        // 2.2 记录工作项状态更新动态
        workItemActivityService.createWorkItemActivity(
                project.getId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_STATUS_UPDATED,
                workItemStatusService.getWorkItemStatus(workItem.getStatusId()).getName(), status.getName());
    }

    @Override
    public void updateWorkItemListStatusByStatusId(Long statusId, Integer status) {
        syncState(statusId, statusId, status);
    }

    @Override
    public Long getWorkItemCountByStatusId(Long statusId) {
        return workItemMapper.selectCountByStatusId(statusId);
    }

    @Override
    public void updateWorkItemListStatusIdAndStatusByStatusId(Long sourceStatusId, Long targetStatusId, Integer targetStatus) {
        syncState(sourceStatusId, targetStatusId, targetStatus);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItemIteration(PmsWorkItemIterationUpdateReqVO updateReqVO, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(updateReqVO.getId());
        // 1.2 校验工作项处于正常状态
        validateActiveWorkItem(workItem);
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockItem(project, workItem, null, userId);
        if (workItem.getSubmittedBy() != null && !userId.equals(workItem.getReviewerId())
                && !projectMemberService.hasProjectManagerPermission(project.getId(), userId)) {
            throw invalidParamException("仅当前处理人或项目管理员可以修改已转交任务的分类");
        }
        // 1.6 校验目标分类属于同一项目
        PmsIterationDO iteration = null;
        if (updateReqVO.getIterationId() != null) {
            iteration = iterationService.getIteration(updateReqVO.getIterationId(), userId);
            if (ObjUtil.notEqual(project.getId(), iteration.getProjectId())) {
                throw exception(WORK_ITEM_ITERATION_INVALID);
            }
        }

        // 2.1 更新所属迭代
        workItemMapper.updateIterationIdById(workItem.getId(), updateReqVO.getIterationId());
        workItemMapper.updateById(new PmsWorkItemDO().setId(workItem.getId()).setRevision(workItem.getRevision() + 1));
        // 2.2 记录工作项迭代更新动态
        workItemActivityService.createWorkItemIterationActivityIfChanged(workItem, userId,
                workItem.getIterationId(), updateReqVO.getIterationId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItemListSort(PmsWorkItemSortReqVO sortReqVO, Long userId) {
        // 1.1 校验目标状态存在
        PmsWorkItemStatusDO status = workItemStatusService.getWorkItemStatus(sortReqVO.getStatusId());
        // 1.2 校验目标状态所属项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(status.getProjectId(), userId);
        // 1.3 校验项目处于进行中
        validateActiveProject(project);

        lockProject(project);
        if (restricted(project, userId)) throw invalidParamException("仅可见相关任务时不能重排整列");
        // 2.1 校验排序列表中的工作项编号不重复
        Set<Long> workItemIds = new LinkedHashSet<>(sortReqVO.getWorkItemIds());
        List<PmsWorkItemDO> workItems = workItemMapper.selectListByStatusId(status.getId());
        if (workItemIds.size() != sortReqVO.getWorkItemIds().size()) {
            throw exception(WORK_ITEM_SORT_INVALID);
        }
        // 2.2 校验排序列表包含目标状态下的全部工作项
        if (workItems.size() != workItemIds.size()
                || ObjUtil.notEqual(workItemIds, convertSet(workItems, PmsWorkItemDO::getId))) {
            throw exception(WORK_ITEM_SORT_INVALID);
        }
        for (PmsWorkItemDO workItem : workItems) {
            // 2.3 校验工作项属于目标项目
            if (ObjUtil.notEqual(status.getProjectId(), workItem.getProjectId())) {
                throw exception(WORK_ITEM_SORT_INVALID);
            }
            // 2.4 校验工作项类型与目标状态一致
            if (ObjUtil.notEqual(status.getWorkItemType(), workItem.getType())) {
                throw exception(WORK_ITEM_SORT_INVALID);
            }
            // 2.5 校验工作项属于目标状态
            if (ObjUtil.notEqual(status.getId(), workItem.getStatusId())) {
                throw exception(WORK_ITEM_SORT_INVALID);
            }
        }

        // 3. 按请求顺序更新列内显示顺序
        Map<Long, Integer> sortMap = new LinkedHashMap<>();
        for (int index = 0; index < sortReqVO.getWorkItemIds().size(); index++) {
            sortMap.put(sortReqVO.getWorkItemIds().get(index), index + 1);
        }
        List<Long> sortedWorkItemIds = new ArrayList<>(workItemIds);
        Collections.sort(sortedWorkItemIds);
        workItemMapper.updateBatch(convertList(sortedWorkItemIds,
                workItemId -> new PmsWorkItemDO().setId(workItemId).setSort(sortMap.get(workItemId))));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateWorkItemListPlanningSort(PmsWorkItemPlanningSortReqVO sortReqVO, Long userId) {
        // 1.1 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(sortReqVO.getProjectId(), userId);
        // 1.2 校验项目处于进行中
        validateActiveProject(project);
        // 1.3 校验目标迭代属于当前项目
        if (sortReqVO.getIterationId() != null) {
            PmsIterationDO iteration = iterationService.getIteration(sortReqVO.getIterationId(), userId);
            if (ObjUtil.notEqual(project.getId(), iteration.getProjectId())) {
                throw exception(WORK_ITEM_SORT_INVALID);
            }
        }

        // 1.4 校验请求包含目标区域内的全部一级工作项
        Set<Long> workItemIds = new LinkedHashSet<>(sortReqVO.getWorkItemIds());
        List<PmsWorkItemDO> workItems = workItemMapper.selectPlanningList(
                sortReqVO.getProjectId(), sortReqVO.getIterationId());
        if (workItemIds.size() != sortReqVO.getWorkItemIds().size() || workItems.size() != workItemIds.size()
                || ObjUtil.notEqual(workItemIds, convertSet(workItems, PmsWorkItemDO::getId))) {
            throw exception(WORK_ITEM_SORT_INVALID);
        }

        // 2. Backlog 按当前用户保存个人顺序
        if (sortReqVO.getIterationId() == null) {
            workItemUserSortService.updateWorkItemUserSortList(
                    sortReqVO.getProjectId(), sortReqVO.getWorkItemIds(), userId);
            return;
        }

        // 3. 迭代内顺序由项目成员共享
        Map<Long, Integer> sortMap = new LinkedHashMap<>();
        for (int index = 0; index < sortReqVO.getWorkItemIds().size(); index++) {
            sortMap.put(sortReqVO.getWorkItemIds().get(index), index + 1);
        }
        List<Long> sortedWorkItemIds = new ArrayList<>(workItemIds);
        Collections.sort(sortedWorkItemIds);
        workItemMapper.updateBatch(convertList(sortedWorkItemIds,
                workItemId -> new PmsWorkItemDO().setId(workItemId).setSort(sortMap.get(workItemId))));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void archiveWorkItem(Long id, Long userId, String reason) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);
        // 1.2 校验工作项处于正常状态
        validateActiveWorkItem(workItem);
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockLifecycleItem(project, workItem, userId);
        if (Boolean.TRUE.equals(workItem.getSummaryTask())) throw invalidParamException("请先处理全部子任务");
        if (workItem.getStatus()!=3) {
            if (StrUtil.isBlank(reason) || reason.length()>500) throw invalidParamException("取消任务请填写原因，最多500字");
            workItemMapper.update(null,new LambdaUpdateWrapper<PmsWorkItemDO>().eq(PmsWorkItemDO::getId,id)
                    .set(PmsWorkItemDO::getCancelReason,reason.trim()));
        }

        // 2.1 归档工作项
        int updateCount = workItemMapper.updateLifecycleStatusByIdAndLifecycleStatus(id, workItem.getLifecycleStatus(),
                PmsWorkItemLifecycleStatusEnum.ARCHIVED.getStatus(), LocalDateTime.now(), null);
        if (updateCount == 0) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        publish(workItem,userId,workItem.getStatus()==3?"archive":"cancel",null,reason);
        refreshParent(workItem.getParentId(), userId);
        // 2.2 记录工作项归档动态
        workItemActivityService.createWorkItemActivity(
                project.getId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_ARCHIVED);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recycleWorkItem(Long id, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);
        // 1.2 校验工作项不在回收站
        if (PmsWorkItemLifecycleStatusEnum.RECYCLED.getStatus().equals(workItem.getLifecycleStatus())) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockLifecycleItem(project, workItem, userId);
        if (Boolean.TRUE.equals(workItem.getSummaryTask()) || workItem.getLifecycleStatus()==1 && workItem.getStatus()!=3)
            throw invalidParamException("请先处理子任务或填写取消原因后再移入回收站");

        // 2.1 将工作项移入回收站
        int updateCount = workItemMapper.updateLifecycleStatusByIdAndLifecycleStatus(id, workItem.getLifecycleStatus(),
                PmsWorkItemLifecycleStatusEnum.RECYCLED.getStatus(), workItem.getArchiveTime(), LocalDateTime.now());
        if (updateCount == 0) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        publish(workItem,userId,"recycle",null,null);
        refreshParent(workItem.getParentId(), userId);
        // 2.2 记录工作项回收动态
        workItemActivityService.createWorkItemActivity(
                project.getId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_RECYCLED);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void restoreWorkItem(Long id, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);
        // 1.2 校验工作项已归档或位于回收站
        if (PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus().equals(workItem.getLifecycleStatus())) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockLifecycleItem(project, workItem, userId);
        if (workItem.getParentId()!=null) {
            validateParentWorkItem(id,project.getId(),workItem.getType(),workItem.getParentId());
            validateSummary(validateWorkItemExists(workItem.getParentId()),project);
        }
        writableMember(project.getId(),workItem.getAssigneeUserId());
        writableMember(project.getId(),workItem.getReviewerId());

        // 2.1 恢复工作项
        int updateCount = workItemMapper.updateLifecycleStatusByIdAndLifecycleStatus(id, workItem.getLifecycleStatus(),
                PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus(), null, null);
        if (updateCount == 0) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        publish(workItem,userId,"restore",null,workItem.getCancelReason());
        refreshParent(workItem.getParentId(), userId);
        // 2.2 记录工作项恢复动态
        workItemActivityService.createWorkItemActivity(
                project.getId(), workItem.getId(), userId, PmsWorkItemActivityContentEnum.WORK_ITEM_RESTORED);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteWorkItemPermanently(Long id, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);
        // 1.2 校验工作项位于回收站
        if (ObjUtil.notEqual(PmsWorkItemLifecycleStatusEnum.RECYCLED.getStatus(), workItem.getLifecycleStatus())) {
            throw exception(WORK_ITEM_DELETE_STATUS_INVALID);
        }
        // 1.3 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 1.4 校验项目处于进行中
        validateActiveProject(project);
        workItem = lockLifecycleItem(project, workItem, userId);
        publish(workItem,userId,"delete",null,workItem.getName());


        // 2.1 解除子工作项和关联需求关系
        workItemMapper.updateListParentIdToNullByParentId(id);
        if (PmsWorkItemTypeEnum.REQUIREMENT.getType().equals(workItem.getType())) {
            workItemMapper.updateListRelatedRequirementIdToNullByRelatedRequirementId(id);
        }
        // 2.2 删除参与人、个人排序、评论、工时和动态
        workItemMemberMapper.deleteListByWorkItemId(id);
        workItemUserSortService.deleteWorkItemUserSortListByWorkItemId(id);
        workItemCommentService.deleteWorkItemCommentListByWorkItemId(id);
        workItemWorkLogService.deleteWorkItemWorkLogListByWorkItemId(id);
        workItemActivityService.deleteWorkItemActivityListByWorkItemId(id);
        // 2.3 删除工作项主记录
        workItemMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteWorkItemListByProjectId(Long projectId) {
        // 1. 删除项目工作项的动态、评论、工时、参与人和个人排序
        workItemActivityService.deleteWorkItemActivityListByProjectId(projectId);
        List<PmsWorkItemDO> workItems = workItemMapper.selectListByProjectId(projectId);
        workItemCommentService.deleteWorkItemCommentListByWorkItemIds(convertSet(workItems, PmsWorkItemDO::getId));
        workItemWorkLogService.deleteWorkItemWorkLogListByProjectId(projectId);
        workItemMemberMapper.deleteListByProjectId(projectId);
        workItemUserSortService.deleteWorkItemUserSortListByProjectId(projectId);

        // 2. 删除项目工作项和看板状态
        workItemMapper.deleteListByProjectId(projectId);
        workItemStatusService.deleteWorkItemStatusListByProjectId(projectId);
    }

    @Override
    public void updateWorkItemListIterationIdToNullByIterationId(Long iterationId) {
        workItemMapper.updateListIterationIdToNullByIterationId(iterationId);
    }

    @Override
    public PmsWorkItemDO getWorkItem(Long id, Long userId) {
        // 1. 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);

        // 2. 校验当前用户可以访问项目
        checkVisible(workItem, projectMemberService.validateProjectReadable(workItem.getProjectId(), userId), userId);
        return workItem;
    }

    @Override
    public PmsWorkItemDO getWritableWorkItem(Long id, Long userId) {
        // 1.1 校验工作项存在
        PmsWorkItemDO workItem = validateWorkItemExists(id);
        // 1.2 校验工作项处于正常状态
        validateActiveWorkItem(workItem);

        // 2.1 校验项目可编辑
        PmsProjectDO project = projectMemberService.validateProjectWritable(workItem.getProjectId(), userId);
        // 2.2 校验项目处于进行中
        validateActiveProject(project);
        checkVisible(workItem, project, userId);
        return workItem;
    }

    @Override
    public PageResult<PmsWorkItemDO> getWorkItemPage(PmsWorkItemPageReqVO pageReqVO, Long userId) {
        // 1.1 校验当前用户可以访问项目
        PmsProjectDO project = projectMemberService.validateProjectReadable(pageReqVO.getProjectId(), userId);
        filterScope(pageReqVO, project, userId);
        // 1.2 校验工作项类型可用
        if (pageReqVO.getType() != null) {
            validateWorkItemType(project, pageReqVO.getType());
        }
        if (CollUtil.isNotEmpty(pageReqVO.getTypes())) {
            pageReqVO.getTypes().forEach(type -> validateWorkItemType(project, type));
        }

        // 2. 待规划页面按当前用户的个人顺序分页；
        // 【特殊】个人排序存在"无排序记录时保持默认顺序"的短路语义，难以在 SQL 中等价表达，待规划区数据量为项目内未规划根工作项，因此内存排序后分页
        if (Boolean.TRUE.equals(pageReqVO.getPlanningOnly()) && Boolean.TRUE.equals(pageReqVO.getUnplannedOnly())) {
            List<PmsWorkItemDO> workItems = workItemMapper.selectListByPlanning(pageReqVO);
            workItemUserSortService.sortWorkItemList(workItems, pageReqVO.getProjectId(), userId);
            return PageUtils.buildPageResult(pageReqVO, workItems);
        }

        // 3. 查询其他工作项分页
        return workItemMapper.selectPage(pageReqVO);
    }

    @Override
    public Map<Long, Map<Integer, Long>> getProjectWorkItemStatusCountMap(Collection<Long> projectIds) {
        if (CollUtil.isEmpty(projectIds)) {
            return Collections.emptyMap();
        }
        return workItemMapper.selectStatusCountMapByProjectIds(projectIds);
    }

    @Override
    public List<PmsWorkItemDO> getWorkItemList(PmsWorkItemPageReqVO pageReqVO, Long userId) {
        // 1. 校验当前用户可以访问项目
        filterScope(pageReqVO, projectMemberService.validateProjectReadable(pageReqVO.getProjectId(), userId), userId);

        // 2. 查询全部符合条件的工作项，工作项类型由查询条件直接过滤
        return workItemMapper.selectList(pageReqVO);
    }

    @Override
    public List<PmsWorkItemDO> getActiveWorkItemListByProjectId(Long projectId) {
        return workItemMapper.selectActiveListByProjectId(projectId);
    }

    @Override
    public List<PmsWorkItemDO> getActiveWorkItemListByIterationId(Long iterationId) {
        return workItemMapper.selectListByIterationId(iterationId);
    }

    @Override
    public Map<Long, Map<Integer, Long>> getIterationWorkItemStatusCountMap(Collection<Long> iterationIds) {
        if (CollUtil.isEmpty(iterationIds)) {
            return Collections.emptyMap();
        }
        return workItemMapper.selectStatusCountMapByIterationIds(iterationIds);
    }

    @Override
    public PageResult<PmsWorkItemDO> getAssignedWorkItemPage(PmsWorkbenchPageReqVO pageReqVO,
                                                              Collection<Long> projectIds, Long userId) {
        if (CollUtil.isEmpty(projectIds)) {
            return PageResult.empty();
        }
        return workItemMapper.selectWorkbenchPage(pageReqVO, projectIds, userId, pageReqVO.getProjectId(),
                pageReqVO.getType(), pageReqVO.getName(), pageReqVO.getStatus(), pageReqVO.getPriority(),
                pageReqVO.getIterationId(), pageReqVO.getEndTime(),
                PmsWorkItemStatusTypeEnum.COMPLETED.getType());
    }

    @Override
    public Map<Integer, Long> getAssignedWorkItemTypeCountMap(PmsWorkbenchPageReqVO pageReqVO,
                                                              Collection<Long> projectIds, Long userId) {
        if (CollUtil.isEmpty(projectIds)) {
            return Collections.emptyMap();
        }
        return workItemMapper.selectWorkbenchTypeCountMap(pageReqVO, projectIds, userId,
                PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus(),
                PmsWorkItemStatusTypeEnum.COMPLETED.getType());
    }

    @Override
    @Transactional(rollbackFor = Exception.class) // 添加事务；行内失败的处理见步骤 3
    public PmsWorkItemImportRespVO importWorkItemList(Long projectId, Integer workItemType,
                                                      List<PmsWorkItemImportExcelVO> importRows, Long userId) {
        // 1. 参数校验
        PmsProjectDO project = projectMemberService.validateProjectWritable(projectId, userId);
        validateActiveProject(project);
        validateWorkItemType(project, workItemType);

        // 2. 查询状态和标签
        Map<String, Long> statusIdMap = convertMap(workItemStatusService.getWorkItemStatusList(projectId, workItemType),
                PmsWorkItemStatusDO::getName, PmsWorkItemStatusDO::getId);
        Map<String, Long> labelIdMap = convertMap(workItemLabelService.getWorkItemLabelList((String) null),
                PmsWorkItemLabelDO::getName, PmsWorkItemLabelDO::getId);

        // 3. 遍历，逐个导入
        // 逐行捕获异常只记录失败原因：该行已写入的数据不随之回滚；
        // 经其它 Bean 的事务方法（如登记工时）抛出的异常，可能把整个导入事务标记为只能回滚，提交时整批回滚
        int successCount = 0;
        Map<Integer, String> failureReasons = new LinkedHashMap<>();
        for (int index = 0; index < importRows.size(); index++) {
            PmsWorkItemImportExcelVO importItem = importRows.get(index);
            int rowNumber = index + 2;
            try {
                // 3.1 转换并校验工作项数据
                PmsWorkItemSaveReqVO saveReqVO = parseImportData(importItem, projectId, workItemType,
                        statusIdMap, labelIdMap);
                var business=PmFields.fromExcel(project.getFieldSchema(),importItem.getBusinessFields(),
                        projectMemberService.hasProjectManagerPermission(projectId,userId));
                saveReqVO.setFieldKeys(business.keys()).setFieldValues(business.values());
                if (importItem.isPreview()) {
                    var values=PmFields.values(project.getFieldSchema(),"task",business.keys(),null,business.values(),"create",saveReqVO.getName());
                    PmFields.validateReferences(project.getFieldSchema(),values,adminUserApi,fieldDepartments);
                    writableMember(projectId,saveReqVO.getAssigneeUserId());
                    if (importItem.getStatusId()!=null) {
                        var target=workItemStatusService.validateWorkItemStatus(importItem.getStatusId(),projectId,workItemType);
                        if (target.getHandlerMode()!=null) throw invalidParamException("导入不能直接进入指定处理状态");
                        if (target.getStatusType()==3) PmFields.values(project.getFieldSchema(),"task",business.keys(),values,null,"done",saveReqVO.getName());
                    }
                    successCount++;
                    continue;
                }
                Long workItemId = createWorkItem(saveReqVO, userId);
                // 3.2 更新指定状态
                if (importItem.getStatusId() != null) {
                    updateWorkItemStatus(new PmsWorkItemStatusUpdateReqVO()
                            .setId(workItemId).setStatusId(importItem.getStatusId()), userId);
                }
                // 3.3 记录工时
                if (importItem.getActualHours() != null) {
                    workItemWorkLogService.createWorkItemWorkLog(new PmsWorkItemWorkLogSaveReqVO()
                            .setWorkItemId(workItemId).setActualHours(importItem.getActualHours())
                            .setRemainingHours(importItem.getRemainingHours() == null
                                    ? 0 : importItem.getRemainingHours()), userId);
                }
                successCount++;
            } catch (Exception ex) {
                failureReasons.put(rowNumber, StrUtil.blankToDefault(ex.getMessage(), "数据校验失败"));
            }
        }
        return PmsWorkItemImportRespVO.builder().successCount(successCount).failureReasons(failureReasons).build();
    }

    /**
     * 将 Excel 导入行转换为工作项保存数据
     *
     * @param importItem 导入行
     * @param projectId 项目编号
     * @param workItemType 工作项类型
     * @param statusIdMap 状态名称与编号的映射
     * @param labelIdMap 标签名称与编号的映射
     * @return 工作项保存数据
     */
    private PmsWorkItemSaveReqVO parseImportData(PmsWorkItemImportExcelVO importItem, Long projectId, Integer workItemType,
                                                 Map<String, Long> statusIdMap, Map<String, Long> labelIdMap) {
        // 1.1 解析导入字段
        importItem.setPriority(importItem.getPriority() == null ? PmsWorkItemPriorityEnum.NONE.getPriority() : importItem.getPriority())
                .setProgress(0)
                .setEstimatedHours(importItem.getEstimatedHours() == null ? 0 : importItem.getEstimatedHours())
                .setWorkItemType(workItemType);
        // 1.2 解析状态
        if (StrUtil.isNotBlank(importItem.getStatusName())) {
            Long statusId = statusIdMap.get(importItem.getStatusName());
            Assert.notNull(statusId, "状态不存在或不属于当前工作项类型：" + importItem.getStatusName());
            importItem.setStatusId(statusId);
        }
        // 1.3 解析标签
        importItem.setLabelIds(new ArrayList<>(convertSet(importItem.getLabels(), labelName -> {
            Long labelId = labelIdMap.get(labelName);
            Assert.notNull(labelId, "标签不存在：" + labelName);
            return labelId;
        })));
        // 1.4 校验导入数据
        ValidationUtils.validate(importItem);

        // 2. 构造并校验工作项
        PmsWorkItemSaveReqVO saveReqVO = BeanUtils.toBean(importItem, PmsWorkItemSaveReqVO.class)
                .setProjectId(projectId).setType(workItemType);
        ValidationUtils.validate(saveReqVO);
        return saveReqVO;
    }

    @Override
    public List<PmsWorkItemBoardRespVO> getWorkItemBoard(PmsWorkItemBoardReqVO queryReqVO, Long userId) {
        // 1.1 校验当前用户可以访问项目
        filterScope(queryReqVO, projectMemberService.validateProjectReadable(queryReqVO.getProjectId(), userId), userId);
        // 1.2 查询看板状态和符合条件的工作项
        List<PmsWorkItemStatusDO> statuses = workItemStatusService
                .getWorkItemStatusList(queryReqVO.getProjectId(), queryReqVO.getType());
        List<PmsWorkItemBoardDO> boards = workItemStatusService
                .getWorkItemBoardList(queryReqVO.getProjectId(), queryReqVO.getType());
        Map<Long, List<PmsWorkItemDO>> workItemListMap = new LinkedHashMap<>();
        for (PmsWorkItemDO workItem : workItemMapper.selectRootList(queryReqVO)) {
            workItemListMap.computeIfAbsent(workItem.getStatusId(), key -> new ArrayList<>()).add(workItem);
        }

        // 2. 按独立看板列顺序组装状态和工作项，未放入看板的状态不展示
        Map<String, List<PmsWorkItemStatusDO>> statusListMap = new LinkedHashMap<>();
        for (PmsWorkItemStatusDO status : statuses) {
            // 空看板状态不属于任何列，不参与看板展示
            if (StrUtil.isBlank(status.getBoardName())) {
                continue;
            }
            statusListMap.computeIfAbsent(status.getBoardName(), key -> new ArrayList<>()).add(status);
        }
        List<PmsWorkItemBoardRespVO> result = new ArrayList<>();
        for (PmsWorkItemBoardDO board : boards) {
            PmsWorkItemBoardRespVO column = new PmsWorkItemBoardRespVO().setId(board.getId())
                    .setName(board.getName()).setStatuses(new ArrayList<>()).setItems(new ArrayList<>());
            for (PmsWorkItemStatusDO status : statusListMap.getOrDefault(board.getName(), Collections.emptyList())) {
                column.getStatuses().add(BeanUtils.toBean(status, PmsWorkItemStatusRespVO.class));
                column.getItems().addAll(BeanUtils.toBean(workItemListMap.getOrDefault(
                        status.getId(), Collections.emptyList()), PmsWorkItemRespVO.class));
            }
            result.add(column);
        }
        return result;
    }

    @Override
    public Map<Long, List<Long>> getWorkItemMemberUserIdListMap(Collection<Long> workItemIds) {
        if (CollUtil.isEmpty(workItemIds)) {
            return Collections.emptyMap();
        }
        List<PmsWorkItemMemberDO> members = workItemMemberMapper.selectListByWorkItemIds(workItemIds);
        return convertMultiMap(members, PmsWorkItemMemberDO::getWorkItemId, PmsWorkItemMemberDO::getUserId);
    }

    @Override
    public List<PmsWorkItemDO> getWorkItemList(Collection<Long> ids) {
        if (CollUtil.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return workItemMapper.selectByIds(ids);
    }

    /**
     * 校验工作项存在
     *
     * @param id 工作项编号
     * @return 工作项
     */
    @VisibleForTesting
    PmsWorkItemDO validateWorkItemExists(Long id) {
        PmsWorkItemDO workItem = workItemMapper.selectById(id);
        if (workItem == null) {
            throw exception(WORK_ITEM_NOT_EXISTS);
        }
        return workItem;
    }

    /**
     * 校验工作项处于正常状态
     *
     * @param workItem 工作项
     */
    @VisibleForTesting
    void validateActiveWorkItem(PmsWorkItemDO workItem) {
        if (ObjUtil.notEqual(PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus(), workItem.getLifecycleStatus())) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
    }

    /**
     * 校验项目处于进行中
     *
     * @param project 项目
     */
    @VisibleForTesting
    void validateActiveProject(PmsProjectDO project) {
        if (project.getProjectState() != null && !"ACTIVE".equals(project.getProjectState())) {
            throw invalidParamException("项目未处于进行中");
        }
        if (ObjUtil.notEqual(PmsProjectStatusEnum.ACTIVE.getStatus(), project.getStatus())) {
            throw exception(PROJECT_STATUS_INVALID);
        }
    }

    /**
     * 校验项目支持工作项类型
     *
     * @param project 项目
     * @param workItemType 工作项类型
     */
    @VisibleForTesting
    void validateWorkItemType(PmsProjectDO project, Integer workItemType) {
        boolean valid = PmsProjectTypeEnum.GENERAL.getType().equals(project.getType())
                ? PmsWorkItemTypeEnum.TASK.getType().equals(workItemType)
                : PmsWorkItemTypeEnum.valueOf(workItemType) != null;
        if (!valid) {
            throw exception(WORK_ITEM_TYPE_INVALID);
        }
    }

    /**
     * 校验工作项的迭代、父工作项、关联需求和缺陷类型
     *
     * @param id 当前工作项编号
     * @param project 项目
     * @param workItemType 工作项类型
     * @param reqVO 工作项信息
     * @param userId 用户编号
     */
    @VisibleForTesting
    void validateWorkItemRelations(Long id, PmsProjectDO project, Integer workItemType,
                                           PmsWorkItemSaveReqVO reqVO, Long userId) {
        if (reqVO.getIterationId() != null) {
            PmsIterationDO iteration = iterationService.getIteration(reqVO.getIterationId(), userId);
            if (ObjUtil.notEqual(project.getId(), iteration.getProjectId())) {
                throw exception(WORK_ITEM_ITERATION_INVALID);
            }
        }
        validateParentWorkItem(id, project.getId(), workItemType, reqVO.getParentId());
        if (reqVO.getParentId()!=null && (id==null || !Objects.equals(reqVO.getParentId(),validateWorkItemExists(id).getParentId()))) {
            var parent=validateWorkItemExists(reqVO.getParentId());
            checkVisible(parent,project,userId);
            validateSummary(parent,project);
        }
        validateRelatedRequirement(project.getId(), workItemType, reqVO.getRelatedRequirementId());
        boolean defectWorkItem = PmsWorkItemTypeEnum.DEFECT.getType().equals(workItemType);
        if (defectWorkItem && reqVO.getDefectType() == null
                || !defectWorkItem && reqVO.getDefectType() != null) {
            throw exception(WORK_ITEM_DEFECT_TYPE_INVALID);
        }
    }

    /**
     * 校验父工作项属于同一项目和类型，且不会形成循环
     *
     * @param id 当前工作项编号
     * @param projectId 项目编号
     * @param workItemType 工作项类型
     * @param parentId 父工作项编号
     */
    @VisibleForTesting
    void validateParentWorkItem(Long id, Long projectId, Integer workItemType, Long parentId) {
        Long currentParentId = parentId;
        Set<Long> visitedIds = new HashSet<>();
        for (int index = 0; index < Short.MAX_VALUE && currentParentId != null; index++) {
            if (ObjUtil.equals(currentParentId, id) || !visitedIds.add(currentParentId)) {
                throw exception(WORK_ITEM_PARENT_INVALID);
            }
            PmsWorkItemDO parent = workItemMapper.selectById(currentParentId);
            if (parent == null || ObjUtil.notEqual(projectId, parent.getProjectId())
                    || ObjUtil.notEqual(workItemType, parent.getType())) {
                throw exception(WORK_ITEM_PARENT_INVALID);
            }
            // 工作项详情只展示单级子项，父工作项不能再挂在其他工作项下
            if (parent.getParentId() != null) {
                throw exception(WORK_ITEM_PARENT_INVALID);
            }
            validateActiveWorkItem(parent);
            currentParentId = parent.getParentId();
        }
        if (currentParentId != null) {
            throw exception(WORK_ITEM_PARENT_INVALID);
        }
    }

    /**
     * 校验关联需求属于同一项目，且当前工作项不是需求
     *
     * @param projectId 项目编号
     * @param workItemType 工作项类型
     * @param requirementId 需求编号
     */
    @VisibleForTesting
    void validateRelatedRequirement(Long projectId, Integer workItemType, Long requirementId) {
        if (requirementId == null) {
            return;
        }
        PmsWorkItemDO requirement = workItemMapper.selectById(requirementId);
        if (PmsWorkItemTypeEnum.REQUIREMENT.getType().equals(workItemType) || requirement == null
                || ObjUtil.notEqual(projectId, requirement.getProjectId())
                || ObjUtil.notEqual(PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus(), requirement.getLifecycleStatus())
                || ObjUtil.notEqual(PmsWorkItemTypeEnum.REQUIREMENT.getType(), requirement.getType())) {
            throw exception(WORK_ITEM_RELATED_REQUIREMENT_INVALID);
        }
    }

    /**
     * 校验负责人和参与人都是项目成员，且账号未停用
     *
     * @param projectId 项目编号
     * @param reqVO 工作项信息
     * @param userId 操作人用户编号
     */
    @VisibleForTesting
    void validateWorkItemMembers(Long projectId, PmsWorkItemSaveReqVO reqVO, Long userId) {
        Set<Long> userIds = new LinkedHashSet<>();
        if (reqVO.getAssigneeUserId() != null) {
            userIds.add(reqVO.getAssigneeUserId());
        }
        userIds.addAll(getMemberUserIds(reqVO, userId));
        projectMemberService.validateProjectMemberList(projectId, userIds);
        adminUserApi.validateUserList(userIds);
    }

    /**
     * 获得工作项参与人，未选择参与人时默认使用操作人
     *
     * @param reqVO 工作项信息
     * @param userId 操作人用户编号
     * @return 参与人用户编号集合
     */
    private Set<Long> getMemberUserIds(PmsWorkItemSaveReqVO reqVO, Long userId) {
        return CollUtil.isEmpty(reqVO.getMemberUserIds()) ? Collections.singleton(userId)
                : new LinkedHashSet<>(reqVO.getMemberUserIds());
    }

    /**
     * 保存工作项参与人关系
     *
     * @param workItemId 工作项编号
     * @param projectId 项目编号
     * @param memberUserIds 参与人用户编号列表
     */
    private void saveWorkItemMembers(Long workItemId, Long projectId, Collection<Long> memberUserIds) {
        if (CollUtil.isEmpty(memberUserIds)) {
            return;
        }
        workItemMemberMapper.insertBatch(convertList(memberUserIds,
                memberUserId -> new PmsWorkItemMemberDO().setProjectId(projectId)
                        .setWorkItemId(workItemId).setUserId(memberUserId)));
    }


    public record Change(Long projectId, Long itemId, Long actor, String kind, Long recipient, String reason) {}

    private void publish(PmsWorkItemDO item, Long uid, String kind, Long recipient, String reason) {
        events.publishEvent(new Change(item.getProjectId(), item.getId(), uid, kind, recipient, reason));
    }

    private boolean restricted(PmsProjectDO project, Long uid) {
        return Boolean.TRUE.equals(project.getRestrictedTasks())
                && !projectMemberService.hasProjectManagerPermission(project.getId(), uid);
    }

    private void filterScope(PmsWorkItemPageReqVO req, PmsProjectDO project, Long uid) {
        req.setViewerId(restricted(project, uid) ? uid : null);
        req.setFieldType(null);
        if (StrUtil.isBlank(req.getFieldId())) return;
        var field=PmFields.schema(project.getFieldSchema(),null).get(req.getFieldId());
        if (field==null || !field.searchable() || !"task".equals(field.scope()) || field.disabled()
                || field.managerOnly() && !projectMemberService.hasProjectManagerPermission(project.getId(),uid))
            throw invalidParamException("该字段不可筛选");
        req.setFieldType(field.type());
        for (String value:new String[]{req.getFieldValue(),req.getFieldEnd()}) {
            if (StrUtil.isBlank(value)) continue;
            try {
                if (field.type().equals("date")) LocalDate.parse(value);
                if (Set.of("integer","number").contains(field.type())) new BigDecimal(value);
            } catch (RuntimeException e) { throw invalidParamException("请检查筛选范围"); }
        }
    }

    private void checkVisible(PmsWorkItemDO item, PmsProjectDO project, Long uid) {
        if (!restricted(project, uid) || uid.equals(item.getAssigneeUserId()) || uid.equals(item.getReviewerId())
                || uid.toString().equals(item.getCreator())) return;
        if (workItemMemberMapper.selectListByWorkItemIds(List.of(item.getId())).stream()
                .noneMatch(m -> uid.equals(m.getUserId()))) throw invalidParamException("无权访问该任务");
    }

    private void lockProject(PmsProjectDO project) {
        projectMemberService.lockActiveProject(project.getId());
    }

    private PmsWorkItemDO lockLifecycleItem(PmsProjectDO project, PmsWorkItemDO item, Long userId) {
        lockProject(project);
        PmsWorkItemDO current = validateWorkItemExists(item.getId());
        checkVisible(current, project, userId);
        if (!projectMemberService.hasProjectManagerPermission(project.getId(), userId)) {
            throw invalidParamException("请联系项目负责人或管理员处理");
        }
        // 等待项目锁期间可能已被其他人归档、回收或恢复，不能覆盖新的生命周期状态。
        if (!Objects.equals(item.getLifecycleStatus(), current.getLifecycleStatus())) {
            throw exception(WORK_ITEM_LIFECYCLE_STATUS_INVALID);
        }
        return current;
    }

    private PmsWorkItemDO lockItem(PmsProjectDO p, PmsWorkItemDO item, Long revision, Long uid) {
        lockProject(p);
        PmsWorkItemDO current = workItemMapper.selectOneForUpdate(PmsWorkItemDO::getId, item.getId());
        if (current == null || revision != null && !revision.equals(current.getRevision())) {
            throw invalidParamException("任务已变更，请刷新后重试");
        }
        validateActiveWorkItem(current);
        checkVisible(current, p, uid);
        return current;
    }

    private void writableMember(Long projectId, Long uid) {
        if (uid == null) return;
        projectMemberService.requireWritableMember(projectId, uid);
    }

    private void prepareOptions(PmsWorkItemSaveReqVO req, PmsProjectDO p, PmsWorkItemDO old, Long uid) {
        if (old != null) {
            boolean manager = projectMemberService.hasProjectManagerPermission(p.getId(), uid);
            if (old.getSubmittedBy()!=null && (!manager && !uid.equals(old.getReviewerId()) ||
                    !Objects.equals(req.getAssigneeUserId(),old.getAssigneeUserId())))
                throw invalidParamException("请由当前处理人修改任务，变更负责人请使用交接");
            if (!Objects.equals(old.getEndTime(), req.getEndTime()) && old.getEndTime() != null) {
                if (!manager) throw invalidParamException("请联系项目管理员修改截止时间");
                if ((req.getEndTime() == null || req.getEndTime().isAfter(old.getEndTime())) && StrUtil.isBlank(req.getReason()))
                    throw invalidParamException("请填写延期原因");
            }
        }
        writableMember(p.getId(), req.getAssigneeUserId());
        var before=PmHandlers.parse(old==null?null:old.getTaskHandlers());
        var selected=req.getTaskHandlers()==null ? before : PmHandlers.parse(req.getTaskHandlers());
        if (!before.equals(selected) && old!=null &&
                (old.getStatus()==3 || !projectMemberService.hasProjectManagerPermission(p.getId(),uid)))
            throw invalidParamException("仅项目管理员能修改未完成任务的状态处理人");
        if (!selected.isEmpty()) {
            var keys=new HashSet<String>();
            for (var state:statusMapper.selectListByProjectIdAndWorkItemType(p.getId(),old==null?req.getType():old.getType()))
                if ("TASK".equals(state.getHandlerMode())) keys.add(state.getFlowKey());
            selected.entrySet().removeIf(e -> !keys.contains(e.getKey()) && Objects.equals(e.getValue(),before.get(e.getKey())));
            if(!keys.containsAll(selected.keySet())) throw invalidParamException("处理人对应的状态已变更，请重新选择");
            if(old==null || old.getStatus()!=3)
                for(Long user:new HashSet<>(selected.values())) writableMember(p.getId(),user);
        }
        req.setTaskHandlers(PmHandlers.encode(selected));
    }

    private void transition(PmsWorkItemDO item, PmsWorkItemStatusDO target, Long uid, String reason, int sort) {
        boolean routed = target.getHandlerMode()!=null;
        boolean complete = target.getStatusType()==3;
        boolean delegated = item.getSubmittedBy()!=null;
        boolean reopen = item.getStatus()==3 && !complete;
        Long owner=item.getAssigneeUserId();
        Long current=delegated ? item.getReviewerId() : owner;
        boolean override=!uid.equals(current);
        if (override && !projectMemberService.hasProjectManagerPermission(item.getProjectId(),uid))
            throw invalidParamException("仅当前处理人或项目管理员可以流转");
        Long delegate=null;
        if (routed) {
            if (owner==null) throw invalidParamException("请先指定任务负责人");
            delegate="PROJECT".equals(target.getHandlerMode()) ? target.getHandlerUserId()
                    : PmHandlers.parse(item.getTaskHandlers()).get(target.getFlowKey());
            if (delegate==null) throw invalidParamException("请先在任务中指定「"+target.getName()+"」的处理人");
            writableMember(item.getProjectId(),delegate);
        }
        boolean transferred=routed && !Objects.equals(delegate,owner);
        boolean returned=delegated && !complete && !transferred;
        if (reopen && StrUtil.isBlank(reason)) throw invalidParamException("重开必须填写原因");
        String action = transferred ? "review" : returned ? "returned"
                : reopen ? "reopen" : complete ? "complete" : "move";
        Long next=transferred ? delegate : owner;
        String detail=(override?"管理员代办 · ":"")+"转入「"+target.getName()+"」"
                +(routed?" · 处理人 #"+next:"")+(StrUtil.isBlank(reason)?"":" · "+reason);
        events.publishEvent(new Change(item.getProjectId(),item.getId(),uid,action,
                Objects.equals(current,next)?null:next,detail));
        workItemMapper.update(null, new LambdaUpdateWrapper<PmsWorkItemDO>()
                .eq(PmsWorkItemDO::getId, item.getId())
                .set(PmsWorkItemDO::getReviewerId, transferred ? delegate : null)
                .set(PmsWorkItemDO::getSubmittedBy, transferred ? uid : null)
                .set(PmsWorkItemDO::getStatusId, target.getId())
                .set(PmsWorkItemDO::getStatus, target.getStatusType())
                .set(PmsWorkItemDO::getSort, sort)
                .set(PmsWorkItemDO::getRevision, item.getRevision() + 1)
                .set(PmsWorkItemDO::getCompletedAt, complete
                        ? (item.getStatus() == 3 ? item.getCompletedAt() : LocalDateTime.now()) : null)
                .set(PmsWorkItemDO::getProgress, complete ? 100 : 0));
    }

    private void syncState(Long source, Long target, int state) {
        for (var item : workItemMapper.selectList(PmsWorkItemDO::getStatusId, source)) {
            boolean changed = item.getStatus() != state;
            if (changed)
                throw invalidParamException("已有任务的状态不能直接更换所属分类，请先迁移任务");
            if (!changed && source.equals(target)) continue;
            workItemMapper.update(null, new LambdaUpdateWrapper<PmsWorkItemDO>().eq(PmsWorkItemDO::getId, item.getId())
                    .set(PmsWorkItemDO::getStatusId, target).set(PmsWorkItemDO::getStatus, state)
                    .set(changed, PmsWorkItemDO::getCompletedAt, state == 3 ? LocalDateTime.now() : null)
                    .set(changed && (state == 3 || item.getStatus() == 3), PmsWorkItemDO::getProgress, state == 3 ? 100 : 0)
                    .setSql("revision=revision+1"));
        }
    }
    @Override
    public Map<Long, Summary> getVisibleSummaries(Collection<Long> ids, Collection<Long> restricted, Long uid) {
        Map<Long,Summary> result=new LinkedHashMap<>();
        if (!ids.isEmpty()) for (var row:workItemMapper.visibleCounts(ids,restricted,uid)) {
            result.put(((Number)row.get("project_id")).longValue(),new Summary(
                    ((Number)row.get("pending")).longValue(),((Number)row.get("processing")).longValue(),
                    ((Number)row.get("completed")).longValue(),((Number)row.get("overdue")).longValue()));
        }
        return result;
    }


    private void validateSummary(PmsWorkItemDO item, PmsProjectDO project) {
        if (item.getReviewerId()!=null || item.getSubmittedBy()!=null || !PmHandlers.parse(item.getTaskHandlers()).isEmpty())
            throw invalidParamException("主任务只汇总状态，请先将指定处理人移到独立任务");
        var keys = item.getFieldKeys()==null ? List.<String>of() :
                JsonUtils.parseArray(item.getFieldKeys(),String.class);
        for (var field : PmFields.schema(project.getFieldSchema(),null).values()) {
            if ("task".equals(field.scope()) && !field.disabled() && (!field.selectedOnly() || keys.contains(field.id()))
                    && ("done".equals(field.required()) || "review".equals(field.required())))
                throw invalidParamException("请先将必填字段「"+field.name()+"」调整到具体执行任务");
        }
    }

    // 任务写操作已持有项目锁。只汇总有效子项，不受查看人的筛选条件影响。
    private void refreshParent(Long pid, Long actor) {
        if (pid==null) return;
        var parent=validateWorkItemExists(pid);
        var children=workItemMapper.selectList(new LambdaQueryWrapper<PmsWorkItemDO>()
                .eq(PmsWorkItemDO::getProjectId,parent.getProjectId()).eq(PmsWorkItemDO::getParentId,pid)
                .eq(PmsWorkItemDO::getLifecycleStatus,PmsWorkItemLifecycleStatusEnum.ACTIVE.getStatus()));
        boolean summary=!children.isEmpty();
        int state=summary && children.stream().allMatch(t -> t.getStatus()==3) ? 3 :
                children.stream().allMatch(t -> t.getStatus()==1) ? 1 : 2;
        if (state==parent.getStatus() && summary==Boolean.TRUE.equals(parent.getSummaryTask())) return;
        var status=statusMapper.selectListByProjectIdAndWorkItemType(parent.getProjectId(),parent.getType()).stream()
                .filter(s -> s.getStatusType()==state && s.getHandlerMode()==null)
                .findFirst().orElseThrow(() -> invalidParamException("请为项目配置未开始、进行中和已完成三类普通状态"));
        // 汇总卡自动跨列时放到末尾，保留用户给子任务选择的落点。
        boolean changedColumn = !Objects.equals(parent.getStatusId(),status.getId());
        Integer last = changedColumn ? workItemMapper.selectMaxSortByStatusId(status.getId()) : null;
        workItemMapper.update(null,new LambdaUpdateWrapper<PmsWorkItemDO>().eq(PmsWorkItemDO::getId,pid)
                .set(changedColumn,PmsWorkItemDO::getSort,last==null?1:last+1)
                .set(PmsWorkItemDO::getSummaryTask,summary).set(PmsWorkItemDO::getStatus,state)
                .set(PmsWorkItemDO::getStatusId,status.getId()).set(PmsWorkItemDO::getProgress,state==3?100:0)
                .set(PmsWorkItemDO::getCompletedAt,state==3?LocalDateTime.now():null).setSql("revision=revision+1"));
        publish(parent,actor,"summary",null,summary?"子任务汇总为"+status.getName():"已无有效子任务，恢复为独立任务");
    }

}
