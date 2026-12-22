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
                                             @RequestParam(defaultValue = "") String reason) {
        var p = manage(projectId);
        boolean allowed = switch (p.getProjectState()) {
            case "ACTIVE" -> Set.of("PAUSED","FINISHED","STOPPED").contains(state);
            case "PAUSED" -> "ACTIVE".equals(state) || "STOPPED".equals(state);
            default -> "ACTIVE".equals(state);
        };
        if (!allowed || reason.length() > 500 || (!"FINISHED".equals(state) && reason.isBlank()))
            throw invalidParamException("请检查状态并填写变更原因");
        if ("FINISHED".equals(state) && tasks.getActiveWorkItemListByProjectId(projectId).stream().anyMatch(i -> i.getStatus() != 3))
            throw invalidParamException("仍有任务未完成，请先处理");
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
        manage(projectId);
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
        int count=0;
        for (var item : tasks.getActiveWorkItemListByProjectId(projectId)) {
            if (item.getStatus()==3) continue;
            boolean assigned = Objects.equals(item.getAssigneeUserId(),fromUser);
            boolean review = Objects.equals(item.getReviewerId(),fromUser);
            if (!assigned && !review) continue;
            if (Objects.equals(item.getReviewerId(),toUser) || Objects.equals(item.getAssigneeUserId(),toUser)
                    || Objects.equals(item.getSubmittedBy(),toUser))
                throw invalidParamException("任务 #{} 交接后执行人与验收人冲突",item.getSerialNumber());
            db.update("update pms_work_item set assignee_user_id=?,reviewer_id=?,revision=revision+1,update_time=now() where tenant_id=? and project_id=? and id=?",
                    assigned ? Long.valueOf(toUser) : item.getAssigneeUserId(),review ? Long.valueOf(toUser) : item.getReviewerId(),
                    tenant(),projectId,item.getId());
            events.publishEvent(new Change(projectId,item.getId(),getLoginUserId(),assigned?"assign":"handover",toUser,fromUser+" → "+toUser));
            count++;
        }
        events.publishEvent(new Change(projectId,null,getLoginUserId(),"handover",null,fromUser+" → "+toUser+" ("+count+")"));
        return success(count);
    }

    @GetMapping("/history")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:query')")
    public CommonResult<List<Map<String,Object>>> history(@RequestParam long projectId) {
        if (!members.hasProjectManagerPermission(projectId,getLoginUserId())) throw invalidParamException("需要项目管理权限");
        return success(db.queryForList("select id,actor,action,details,item_id,created_at from pms_project_event where tenant_id=? and project_id=? order by id desc limit 200",tenant(),projectId));
    }

    @GetMapping("/files")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:query')")
    public CommonResult<List<Map<String,Object>>> files(@RequestParam long projectId, @RequestParam(required=false) Long itemId) {
        var p = members.validateProjectMember(projectId,getLoginUserId());
        var result = db.queryForList("""
                select id,folder,name,version,item_id,locked,created_at,uploader,removed_at,octet_length(payload) as bytes
                from pms_project_file where tenant_id=? and project_id=? order by id desc
                """, tenant(), projectId);
        boolean admin = members.hasProjectManagerPermission(projectId,getLoginUserId());
        Set<Long> allowed = new HashSet<>();
        if (Boolean.TRUE.equals(p.getRestrictedTasks()) && !admin) {
            tasks.getWorkItemList(new PmsWorkItemPageReqVO().setProjectId(projectId),getLoginUserId()).forEach(i -> allowed.add(i.getId()));
        }
        result.removeIf(row -> itemId != null && !itemId.equals(row.get("item_id"))
                || !admin && (row.get("removed_at") != null || Boolean.TRUE.equals(p.getRestrictedTasks())
                && row.get("item_id") != null && !allowed.contains(row.get("item_id"))));
        return success(result);
    }

    private void fileAccess(long pid, Long iid, boolean write) {
        members.validateProjectMember(pid,getLoginUserId());
        if (write) {
            members.lockActiveProject(pid);
            members.validateProjectWritable(pid,getLoginUserId());
        }
        if (iid == null) return;
        var item = tasks.getWorkItem(iid,getLoginUserId());
        if (item.getProjectId() != pid) throw invalidParamException("文件与项目不匹配");
        if (write && (item.getLifecycleStatus()!=1 || item.getStatus()==3 || item.getSubmittedBy()!=null))
            throw invalidParamException("请退回或重开后再修改成果");
    }

    @PostMapping("/upload")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:update')")
    @Transactional(rollbackFor=Exception.class)
    public CommonResult<Long> upload(@RequestParam long projectId, @RequestParam(required=false) Long itemId,
            @RequestParam(defaultValue="项目资料") String folder, @RequestParam MultipartFile file) throws IOException {
        fileAccess(projectId,itemId,true);
        String name=file.getOriginalFilename();
        if (file.isEmpty() || file.getSize()>20L*1024*1024 || name==null || name.isBlank() || name.length()>255
                || name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl)
                || folder.isBlank() || folder.length()>120) throw invalidParamException("文件名或目录无效，单文件限 20 MB");
        var id=db.queryForObject("""
                insert into pms_project_file(tenant_id,project_id,item_id,folder,name,version,payload,uploader)
                values(?,?,?,?,?,(select coalesce(max(version),0)+1 from pms_project_file
                  where tenant_id=? and project_id=? and item_id is not distinct from ? and folder=? and name=?),?,?) returning id
                """,Long.class,tenant(),projectId,itemId,folder,name,tenant(),projectId,itemId,folder,name,file.getBytes(),getLoginUserId());
        events.publishEvent(new Change(projectId,itemId,getLoginUserId(),"upload",null,String.valueOf(id)));
        return success(id);
    }

    @GetMapping("/download")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:query')")
    public ResponseEntity<byte[]> download(@RequestParam long id) {
        var file=db.queryForMap("select project_id,item_id,name from pms_project_file where tenant_id=? and id=? and removed_at is null",tenant(),id);
        long pid=(Long)file.get("project_id");
        Long iid=(Long)file.get("item_id");
        fileAccess(pid,iid,false);
        members.requireWritableMember(pid,getLoginUserId());
        byte[] content=db.queryForObject("select payload from pms_project_file where tenant_id=? and id=? and removed_at is null",byte[].class,tenant(),id);
        events.publishEvent(new Change(pid,iid,getLoginUserId(),"download",null,String.valueOf(id)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-Type-Options","nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename((String)file.get("name"),StandardCharsets.UTF_8).build().toString()).body(content);
    }

    @PostMapping("/trash")
    @PreAuthorize("@ss.hasPermission('pms:pm:work-item:update')")
    @Transactional
    public CommonResult<Boolean> trash(@RequestParam long id, @RequestParam boolean restore) {
        var file=db.queryForMap("select project_id,item_id from pms_project_file where tenant_id=? and id=?",tenant(),id);
        long pid=(Long)file.get("project_id");
        Long iid=(Long)file.get("item_id");
        manage(pid);
        fileAccess(pid,iid,true);
        int changed=db.update("update pms_project_file set removed_at=case when ? then null else now() end where tenant_id=? and id=? and locked=false",
                restore,tenant(),id);
        if (changed!=1) throw invalidParamException("已提交的文件版本受保护");
        events.publishEvent(new Change(pid,iid,getLoginUserId(),restore?"restoreFile":"removeFile",null,String.valueOf(id)));
        return success(true);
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
}
