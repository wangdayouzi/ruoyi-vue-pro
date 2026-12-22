package cn.iocoder.yudao.module.pms.job.pm;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.module.pms.service.pm.workitem.PmsWorkItemServiceImpl.Change;
import cn.iocoder.yudao.module.system.api.dingtalk.DingTalkNotificationGuard;
import cn.iocoder.yudao.module.system.api.dingtalk.DingTalkNotificationQueue;
import cn.iocoder.yudao.module.system.api.dingtalk.dto.DingTalkMessageSendReqDTO;
import cn.iocoder.yudao.module.system.api.mail.MailSendApi;
import cn.iocoder.yudao.module.system.api.mail.dto.MailSendSingleToUserReqDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** 业务事务只登记事件。Quartz 在租户上下文中投递，钉钉实际发送前再次校验。 */
@Component
@RequiredArgsConstructor
public class PmsNotificationJob implements JobHandler, DingTalkNotificationGuard {
    private final JdbcTemplate db;
    private final org.springframework.beans.factory.ObjectProvider<DingTalkNotificationQueue> ding;
    private final MailSendApi mail;
    @Value("${pms.pm.notifications.enabled:false}") private boolean enabled;
    @Value("${pms.pm.notifications.web-url:}") private String web;
    @Value("${pms.pm.notifications.mobile-url:}") private String mobile;
    private static final Map<String,String> LABELS=Map.of("assign","任务分派","review","待验收","returned","验收退回",
            "deadline","截止日期变更","due","即将到期","late","任务逾期","state","项目状态变更","mention","有人提到你",
            "transfer","任务转交","handover","任务交接");

    private long tenant() { return TenantContextHolder.getRequiredTenantId(); }
    @Override public String businessType() { return "pms_task"; }

    @EventListener
    public void record(Change e) {
        String reason=e.reason();
        if (Set.of("review","complete","approved").contains(e.kind())) {
            List<Long> files=db.queryForList("select id from pms_project_file where tenant_id=? and item_id=? and removed_at is null order by id",
                    Long.class,tenant(),e.itemId());
            if (files.isEmpty() && Boolean.TRUE.equals(db.queryForObject(
                    "select require_file from pms_work_item where tenant_id=? and id=?",Boolean.class,tenant(),e.itemId())))
                throw invalidParamException("请先在任务文件中上传交付成果");
            db.update("update pms_project_file set locked=true where tenant_id=? and item_id=? and removed_at is null",tenant(),e.itemId());
            reason="文件版本 ID "+files;
        }
        Long event=db.queryForObject("""
                insert into pms_project_event(tenant_id,project_id,item_id,actor,action,details)
                values(?,?,?,?,?,?) returning id
                """,Long.class,tenant(),e.projectId(),e.itemId(),e.actor(),e.kind(),reason);
        if (!enabled || !LABELS.containsKey(e.kind())) return;
        Set<Long> recipients=new LinkedHashSet<>();
        if (e.recipient()!=null) recipients.add(e.recipient());
        if ("state".equals(e.kind())) recipients.addAll(db.queryForList(
                "select user_id from pms_project_member where tenant_id=? and project_id=? and deleted=0",Long.class,tenant(),e.projectId()));
        if ("deadline".equals(e.kind())) recipients.addAll(db.queryForList("""
                select m.user_id from pms_project_member m join pms_work_item w on w.project_id=m.project_id and w.tenant_id=m.tenant_id
                where m.deleted=0 and m.level=1 and w.milestone and m.tenant_id=? and w.id=?
                """,Long.class,tenant(),e.itemId()));
        recipients.remove(e.actor());
        for (Long user : recipients) enqueue(e.projectId(),e.itemId(),user,e.kind(),"event."+event,null);
    }

    private String policy(long pid,String kind) {
        String json=db.queryForObject("select notice_policy from pms_project where tenant_id=? and id=?",String.class,tenant(),pid);
        if (json==null || json.isBlank()) return "off";
        try {
            return String.valueOf(JsonUtils.parseObject(json,Map.class).get(kind));
        } catch (RuntimeException ignored) { return "off"; }
    }

    private void enqueue(long pid, Long iid,long user,String kind,String key,LocalDateTime due) {
        String mode=policy(pid,kind);
        for (String channel : List.of("ding","mail")) {
            if (!"both".equals(mode) && !channel.equals(mode)) continue;
            db.update("""
                    insert into pms_delivery(tenant_id,project_id,item_id,recipient,kind,channel,dedup_key,due_at)
                    values(?,?,?,?,?,?,?,?) on conflict do nothing
                    """,tenant(),pid,iid,user,kind,channel,key,due);
        }
    }

    private void reminders() {
        if (LocalTime.now().getHour()<9) return;
        var rows=db.queryForList("""
                select w.project_id,w.id,w.assignee_user_id,w.end_time,w.milestone,m.user_id owner_id
                from pms_work_item w join pms_project p on w.project_id=p.id and w.tenant_id=p.tenant_id
                left join pms_project_member m on m.project_id=p.id and m.tenant_id=p.tenant_id and m.level=1 and m.deleted=0
                where p.tenant_id=? and p.deleted=0 and p.status=1 and p.project_state='ACTIVE' and p.notice_policy is not null
                and w.lifecycle_status=1 and w.deleted=0 and w.status<>3 and w.assignee_user_id is not null
                and (w.end_time<now() or w.end_time::date=current_date+1)
                """,tenant());
        for (var row:rows) {
            LocalDateTime due=((java.sql.Timestamp)row.get("end_time")).toLocalDateTime();
            String kind=due.isBefore(LocalDateTime.now())?"late":"due";
            String key=kind+"."+row.get("id")+"."+LocalDate.now();
            Set<Long> users=new HashSet<>();
            users.add((Long)row.get("assignee_user_id"));
            if (Boolean.TRUE.equals(row.get("milestone")) || due.plusDays(2).isBefore(LocalDateTime.now()))
                users.add((Long)row.get("owner_id"));
            for (Long user:users) if(user!=null) enqueue((Long)row.get("project_id"),(Long)row.get("id"),user,kind,key,due);
        }
    }

    @Override
    public boolean applicable(String businessId, LocalDateTime expires) {
        if (!enabled || businessId == null || !businessId.matches("pms[.][0-9]{1,18}")) return false;
        long id = Long.parseLong(businessId.substring(4));
        if (!valid(id)) return false;
        var row = db.queryForMap("select project_id,kind from pms_delivery where tenant_id=? and id=?", tenant(), id);
        return Set.of("both", "ding").contains(policy((Long) row.get("project_id"), (String) row.get("kind")));
    }

    private boolean valid(long id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from pms_delivery d join pms_project p on d.tenant_id=p.tenant_id and d.project_id=p.id
                join pms_project_member m on m.project_id=p.id and m.tenant_id=p.tenant_id and m.user_id=d.recipient and m.deleted=0
                join system_users u on u.id=m.user_id and u.tenant_id=m.tenant_id and u.deleted=0 and u.status=0
                left join pms_work_item w on w.id=d.item_id and w.tenant_id=d.tenant_id and w.project_id=d.project_id
                where d.tenant_id=? and d.id=? and p.deleted=0 and p.status=1
                and (d.kind='state' or (p.project_state='ACTIVE' and w.deleted=0 and w.lifecycle_status=1
                and (not p.restricted_tasks or m.level<=2 or d.recipient in(w.assignee_user_id,w.reviewer_id)
                  or w.creator=d.recipient::text or exists(select 1 from pms_work_item_member a where a.work_item_id=w.id
                    and a.tenant_id=w.tenant_id and a.user_id=d.recipient and a.deleted=0))
                and case when d.kind='review' then w.submitted_by is not null and d.recipient=w.reviewer_id
                         when d.kind in ('late','due') then w.status<>3 and w.end_time=d.due_at and
                              (d.recipient=w.assignee_user_id or m.level=1) and d.created_at::date=current_date
                         when d.kind in ('assign','returned','deadline') then w.status<>3 and
                              (d.recipient=w.assignee_user_id or (d.kind='deadline' and m.level=1))
                         else true end)))
                """,Boolean.class,tenant(),id));
    }

    @Override
    @TenantJob
    public String execute(String param) {
        if (!enabled || web.isBlank() || mobile.isBlank()) return "项目通知未启用或未配置访问地址";
        reminders();
        db.update("""
                update pms_delivery d set state=case q.status when 2 then 'SENT' when 3 then 'UNKNOWN'
                    when 4 then 'FAILED' else 'CANCELLED' end,last_error=left(q.error_message,500)
                from system_dingtalk_notification_queue q where d.channel='ding' and d.state='QUEUED'
                and d.tenant_id=? and q.tenant_id=d.tenant_id and q.request_id='pms.'||d.id||'.'||d.attempts and q.status>=2
                """,tenant());
        db.update("""
                update pms_delivery d set state=case when l.send_status=10 then 'SENT' else 'FAILED' end
                from system_mail_log l where d.channel='mail' and d.state='QUEUED' and d.tenant_id=?
                and d.log_id=l.id and l.send_status<>0
                """,tenant());
        db.update("update pms_delivery set state='UNKNOWN' where tenant_id=? and state='SENDING' and run_at<now()-interval '15 minutes'",tenant());
        var pending=db.queryForList("""
                update pms_delivery set state='SENDING',attempts=attempts+1,run_at=now() where id in
                (select id from pms_delivery where tenant_id=? and state='PENDING' and run_at<=now()
                 order by id limit 100 for update skip locked) returning *
                """,tenant());
        for (var row:pending) {
            long id=(Long)row.get("id"),pid=(Long)row.get("project_id"),uid=(Long)row.get("recipient");
            String kind=(String)row.get("kind"),channel=(String)row.get("channel"),key="pms."+id+"."+row.get("attempts");
            Long iid=(Long)row.get("item_id");
            try {
                String mode=policy(pid,kind);
                if (!valid(id) || !(mode.equals("both") || mode.equals(channel))) {
                    finish(id,"CANCELLED",null,null);
                    continue;
                }
                String pc=web+"/pms/pm/project/detail/"+pid+"?tabs=task"+(iid==null?"":"&workItemId="+iid);
                String app=mobile+"/pages-pms/pm/"+(iid==null?"project/detail/index?id="+pid:"workitem/detail/index?id="+iid);
                String title=LABELS.get(kind)+" · 项目 #"+pid+(iid==null?"":" 任务 #"+iid);
                Long log=null;
                if (channel.equals("ding")) {
                    var req=new DingTalkMessageSendReqDTO().setRequestId(key).setBusinessId("pms."+id).setUserIds(List.of(uid))
                            .setTemplateCode("pms_task").setParams(Map.of("subject",title,"link",app,"pcLink",pc));
                    ding.getObject().enqueue(req,LocalDateTime.now(),LocalDateTime.now().plusDays(1),businessType());
                } else {
                    log=mail.sendSingleMailToAdmin(new MailSendSingleToUserReqDTO().setUserId(uid)
                            .setTemplateCode("pms_task").setTemplateParams(Map.of("subject",title,"link",app,"pcLink",pc)));
                }
                finish(id,"QUEUED",log,null);
            } catch (cn.iocoder.yudao.framework.common.exception.ServiceException ex) {
                finish(id,"FAILED",null,ex.getMessage());
            } catch (RuntimeException ex) {
                finish(id,"UNKNOWN",null,ex.getClass().getSimpleName());
            }
        }
        return "已处理 "+pending.size()+" 条项目通知";
    }

    private void finish(long id,String state,Long log,String error) {
        db.update("update pms_delivery set state=?,log_id=?,last_error=left(?,500) where tenant_id=? and id=?",
                state,log,error,tenant(),id);
    }
}
