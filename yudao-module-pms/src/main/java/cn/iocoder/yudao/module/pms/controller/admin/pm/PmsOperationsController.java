package cn.iocoder.yudao.module.pms.controller.admin.pm;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.pms.controller.admin.pm.workitem.vo.workitem.PmsWorkItemPageReqVO;
import cn.iocoder.yudao.module.pms.dal.dataobject.pm.project.PmsProjectDO;
import cn.iocoder.yudao.module.pms.service.pm.project.PmsProjectMemberService;
import cn.iocoder.yudao.module.pms.service.pm.project.PmsProjectService;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemService;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemServiceImpl.Change;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import cn.iocoder.yudao.module.pms.service.pm.project.PmFlow;
import cn.iocoder.yudao.module.pms.service.pm.project.PmHandlers;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import java.io.IOException;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/pms/pm/operations")
@RequiredArgsConstructor
public class PmsOperationsController {
    private final JdbcTemplate db;
    private final PmsProjectMemberService members;
    private final PmsProjectService projects;
    private final PmsWorkItemService tasks;
    private final ApplicationEventPublisher events;

    private long tenant() { return TenantContextHolder.getRequiredTenantId(); }

    private PmsProjectDO manage(long pid) {
        if (!members.hasProjectManagerPermission(pid, getLoginUserId())) throw invalidParamException("需要项目管理权限");
        var p = projects.getProjectForUpdate(pid);
        if (p == null || p.getStatus() != 1) throw invalidParamException("无法修改此项目");
        return p;
    }

    @PostMapping("/state")
    @Transactional
    @PreAuthorize("@ss.hasPermission('pms:pm:project:update')")
    public CommonResult<Boolean> changeState(@RequestParam long projectId, @RequestParam String state,
                                             @RequestParam(defaultValue = "") String reason, @RequestParam(defaultValue = "") String disposition) {
        var p = manage(projectId);
        boolean allowed = switch (p.getProjectState()) {
            case "ACTIVE" -> Set.of("PAUSED","FINISHED","STOPPED").contains(state);
            case "PAUSED" -> "ACTIVE".equals(state) || "STOPPED".equals(state);
            default -> "ACTIVE".equals(state);
        };
        if (!allowed || reason.length() > 500 || (!"FINISHED".equals(state) && reason.isBlank()))
            throw invalidParamException("请检查状态并填写变更原因");
        if ("STOPPED".equals(state)) {
            if (disposition.isBlank() || disposition.length()>500) throw invalidParamException("请说明剩余工作的去向，最多500字");
            reason+="，剩余工作处置："+disposition.trim();
        }
        if ("FINISHED".equals(state)) {
            if (!members.hasProjectOwnerPermission(projectId,getLoginUserId())) throw invalidParamException("只有项目负责人可以结项");
            var active = tasks.getActiveWorkItemListByProjectId(projectId);
            Set<Long> parents = new java.util.HashSet<>();
            active.forEach(task -> parents.add(task.getParentId()));
            var blockers = active.stream().filter(task -> task.getStatus()!=3 || parents.contains(task.getId()) && !Boolean.TRUE.equals(task.getSummaryTask()))
                    .limit(10).map(task -> "#" + task.getSerialNumber() + " " + task.getName()).toList();
            if (!blockers.isEmpty()) throw invalidParamException("请先完成 " + String.join("、",blockers));
        }
        db.update("update pms_project set project_state=?,actual_end=case when ? then now() end,update_time=now() where tenant_id=? and id=?",
                state, Set.of("FINISHED","STOPPED").contains(state),tenant(),projectId);
        events.publishEvent(new Change(projectId,null,getLoginUserId(),"state",null,state+" "+reason));
        return success(true);
    }

    @PostMapping("/handover")
    @Transactional
    @PreAuthorize("@ss.hasPermission('pms:pm:project-member:update')")
    public CommonResult<Integer> handover(@RequestParam long projectId, @RequestParam long fromUser,
                                         @RequestParam long toUser, @RequestParam(defaultValue="false") boolean owner) {
        if (!"ACTIVE".equals(manage(projectId).getProjectState())) throw invalidParamException("请在进行中的项目办理交接");
        if (db.queryForObject("select count(*) from pms_project_member where tenant_id=? and project_id=? and user_id=? and deleted=0",Integer.class,tenant(),projectId,fromUser)!=1)
            throw invalidParamException("原成员已不在项目中，请刷新");
        if (fromUser == toUser) throw invalidParamException("请指定不同的接手人");
        members.requireWritableMember(projectId, toUser);
        if (owner) {
            if (!members.hasProjectOwnerPermission(projectId,getLoginUserId()))
                throw invalidParamException("需要项目拥有者权限");
            int changed = db.update("update pms_project_member set level=2 where tenant_id=? and project_id=? and user_id=? and level=1 and deleted=0",
                    tenant(),projectId,fromUser);
            if (changed != 1) throw invalidParamException("原拥有者已变更");
            db.update("update pms_project_member set level=1 where tenant_id=? and project_id=? and user_id=? and deleted=0",tenant(),projectId,toUser);
        }
        db.update("update pms_work_item_status set handler_user_id=? where tenant_id=? and project_id=? and deleted=0 and handler_user_id=?",
                toUser,tenant(),projectId,fromUser);
        int count=0;
        for (var item : tasks.getActiveWorkItemListByProjectId(projectId)) {
            if (item.getStatus()==3) continue;
            boolean assigned = Objects.equals(item.getAssigneeUserId(),fromUser);
            boolean review = Objects.equals(item.getReviewerId(),fromUser);
            var handlers=PmHandlers.parse(item.getTaskHandlers());
            boolean future=handlers.containsValue(fromUser);
            if (!assigned && !review && !future) continue;
            handlers.replaceAll((key,user)->Objects.equals(user,fromUser)?toUser:user);
            db.update("update pms_work_item set assignee_user_id=?,reviewer_id=?,task_handlers=?,revision=revision+1,update_time=now() where tenant_id=? and project_id=? and id=?",
                    assigned ? Long.valueOf(toUser) : item.getAssigneeUserId(),review ? Long.valueOf(toUser) : item.getReviewerId(),
                    PmHandlers.encode(handlers),tenant(),projectId,item.getId());
            if (review && item.getSubmittedBy()!=null)
                events.publishEvent(new Change(projectId,item.getId(),getLoginUserId(),"review",toUser,"当前处理事项转交"));
            events.publishEvent(new Change(projectId,item.getId(),getLoginUserId(),assigned?"assign":"handover",review && item.getSubmittedBy()!=null ? null : toUser,fromUser+" → "+toUser));
            count++;
        }
        events.publishEvent(new Change(projectId,null,getLoginUserId(),"handover",null,fromUser+" → "+toUser+" ("+count+")"));
        return success(count);
    }

    @GetMapping("/history")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:query')")
    public CommonResult<List<Map<String,Object>>> history(@RequestParam long projectId, @RequestParam(defaultValue="0") long beforeId) {
        if (!members.hasProjectManagerPermission(projectId,getLoginUserId())) throw invalidParamException("需要项目管理权限");
        return success(db.queryForList("select id,actor,action,details,item_id,created_at from pms_project_event where tenant_id=? and project_id=? and id<? order by id desc limit 51",tenant(),projectId,beforeId>0?beforeId:Long.MAX_VALUE));
    }

    @GetMapping("/deliveries")
    @PreAuthorize("@ss.hasPermission('pms:pm:project:query')")
    public CommonResult<List<Map<String,Object>>> deliveries(@RequestParam long projectId) {
        if (!members.hasProjectManagerPermission(projectId,getLoginUserId())) throw invalidParamException("需要项目管理权限");
        return success(db.queryForList("select id,recipient,kind,channel,item_id,state,last_error,created_at from pms_delivery where tenant_id=? and project_id=? order by id desc limit 100",
                tenant(),projectId));
    }

    @PostMapping("/retry")
    @Transactional
    @PreAuthorize("@ss.hasPermission('pms:pm:project:update')")
    public CommonResult<Boolean> retry(@RequestParam long projectId,@RequestParam long id) {
        manage(projectId);
        if (db.update("update pms_delivery set state='PENDING',run_at=now(),last_error=null where tenant_id=? and project_id=? and id=? and state='FAILED'",
                tenant(),projectId,id)!=1) throw invalidParamException("仅明确失败的通知可补发");
        return success(true);
    }
    private List<PmFlow> flow(long pid) {
        return db.query("""
            select s.*, (select count(*) from pms_work_item w where w.tenant_id=s.tenant_id and w.project_id=s.project_id
              and w.status_id=s.id and w.deleted=0) tasks
            from pms_work_item_status s where s.tenant_id=? and s.project_id=? and s.work_item_type=3
              and s.deleted=0 order by s.sort,s.id
            """,(rs,i)->new PmFlow(rs.getLong("id"), Optional.ofNullable(rs.getString("flow_key")).orElse("s"+rs.getLong("id")),
                rs.getString("name"),rs.getString("color"),rs.getInt("status_type"),rs.getBoolean("default_status"),
                rs.getString("allowed_next"),null,rs.getLong("tasks"),rs.getString("handler_mode")!=null,rs.getObject("handler_user_id",Long.class)),tenant(),pid);
    }

    @GetMapping("/flow")
    @PreAuthorize("@ss.hasPermission('pms:pm:project:update')")
    public CommonResult<List<PmFlow>> readFlow(@RequestParam long projectId) {
        if (!members.hasProjectManagerPermission(projectId,getLoginUserId())) throw invalidParamException("需要管理权限");
        return success(flow(projectId));
    }

    public record FlowEdit(List<PmFlow> before,List<PmFlow> rows) {}
    @PostMapping("/flow")
    @PreAuthorize("@ss.hasPermission('pms:pm:project:update')")
    @Transactional
    public CommonResult<Boolean> saveFlow(@RequestParam long projectId,@RequestBody FlowEdit edit) {
        var p=manage(projectId);
        if (!"ACTIVE".equals(p.getProjectState())) throw invalidParamException("项目不可编辑");
        var old=flow(projectId);
        if (!old.equals(edit.before())) throw invalidParamException("状态或任务数有变化，请重新加载");
        var active=edit.rows().stream().filter(r->r.replacement()==null).toList();
        PmFlow.validate(active);
        var ids=new HashSet<Long>();
        for (var row:edit.rows()) if (row.id()!=null && !ids.add(row.id())) throw invalidParamException("重复状态");
        if (!ids.equals(new HashSet<>(old.stream().map(PmFlow::id).toList()))) throw invalidParamException("请保留原状态或指定替换状态");
        for (var prior:old) {
            var row=edit.rows().stream().filter(r->prior.id().equals(r.id())).findFirst().orElseThrow();
            if (row.statusType()!=prior.statusType() || !prior.code().equals(row.code())) throw invalidParamException("已有状态不能改变统计分类或标识");
            if (prior.count()>0 && (!Objects.equals(row.mode(),prior.mode()) || !Objects.equals(row.handlerUserId(),prior.handlerUserId())))
                throw invalidParamException("请先移出「"+prior.name()+"」中的任务，再修改处理人规则。人员调整可使用成员交接");
            if (row.replacement()==null) continue;
            if (prior.defaultStatus() || prior.review() && prior.count()>0
                    || active.stream().noneMatch(r->!r.review() && row.replacement().equals(r.id()) && r.statusType()==prior.statusType()))
                throw invalidParamException("默认状态和有任务的指定处理状态不可停用，替代状态必须是同类普通状态");
            db.update("update pms_work_item set status_id=?, revision=revision+1,update_time=now() where tenant_id=? and project_id=? and status_id=? and deleted=0",
                    row.replacement(),tenant(),projectId,row.id());
            db.update("update pms_work_item_status set deleted=1 where tenant_id=? and project_id=? and id=?",tenant(),projectId,row.id());
        }
        db.update("update pms_work_item_board set deleted=1 where tenant_id=? and project_id=? and work_item_type=3 and deleted=0",tenant(),projectId);
        int sort=0;
        for (var row:active) {
            String name=row.name().trim();
            sort+=10;
            if (row.id()==null) db.update("""
                insert into pms_work_item_status(id,tenant_id,project_id,work_item_type,name,board_name,flow_key,color,status_type,default_status,allowed_next,sort,creator)
                values(nextval('pms_work_item_status_seq'),?,?,3,?,?,?,?,?,?,?,?,?)
                """,tenant(),projectId,name,name,row.code(),row.color(),row.statusType(),row.defaultStatus(),row.allowedNext(),sort,getLoginUserId().toString());
            else db.update("""
                update pms_work_item_status set name=?,board_name=?,flow_key=?,color=?,default_status=?,allowed_next=?,sort=?,update_time=now(),updater=?
                where tenant_id=? and project_id=? and id=?
                """,name,name,row.code(),row.color(),row.defaultStatus(),row.allowedNext(),sort,getLoginUserId().toString(),tenant(),projectId,row.id());
            if(row.handlerUserId()!=null) {
                if(!row.review()) throw invalidParamException("普通状态不能指定处理人");
                members.requireWritableMember(projectId,row.handlerUserId());
            }
            db.update("update pms_work_item_status set handler_mode=?,handler_user_id=? where tenant_id=? and project_id=? and work_item_type=3 and deleted=0 and flow_key=?",
                    row.mode(),row.handlerUserId(),tenant(),projectId,row.code());
            db.update("""
                insert into pms_work_item_board(id,tenant_id,project_id,work_item_type,name,sort,creator)
                values(nextval('pms_work_item_board_seq'),?,?,3,?,?,?)
                """,tenant(),projectId,name,sort,getLoginUserId().toString());
        }
        events.publishEvent(new Change(projectId,null,getLoginUserId(),"statusConfig",null,JsonUtils.toJsonString(edit)));
        return success(true);
    }

}
