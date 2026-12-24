package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.infra.api.number.NumberRuleApi;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.reagent.api.item.ReagentItemApi;
import cn.iocoder.yudao.module.system.api.dict.DictDataApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class QualityReviewService {
    private final JdbcTemplate db;
    private final QualityAccess access;
    private final ReagentItemApi projects;
    private final DictDataApi dictionaries;
    private final AdminUserApi users;
    private final NumberRuleApi numbers;

    public record Review(long id, long owner, Long project, String reportNo, String status,
                         Long current, int lockVersion) {}
    public record Version(long id, int number, Long previous, long editor, String status, String templateVersion, Snapshot snapshot) {}
    public record Detail(Review review, Version version) {}

    public Review read(long id, boolean lock) {
        access.require("review:query");
        var result=lookup(id,lock);
        if(result.owner()!=access.actor() && !access.all("review"))
            throw new AccessDeniedException("报告不存在或无访问权限");
        return result;
    }

    private Review lookup(long id,boolean lock) {
        var rows = db.query("""
                SELECT * FROM quality_review WHERE tenant_id=? AND id=? AND deleted=0
                """ + (lock ? " FOR UPDATE" : ""), (r,n) -> new Review(id,r.getLong("owner_user_id"),
                r.getObject("project_id",Long.class),r.getString("report_no"),r.getString("status"),
                r.getObject("current_version_id",Long.class),r.getInt("lock_version")),access.tenant(),id);
        if (rows.isEmpty())
            throw new AccessDeniedException("报告不存在或无访问权限");
        return rows.get(0);
    }

    private Version load(long review, Long version) {
        var rows = db.query("""
                SELECT * FROM quality_review_version WHERE tenant_id=? AND review_id=?
                """ + (version==null ? " AND status='EDITING'" : " AND id=? AND status<>'DISCARDED'"),
                (r,n) -> new Version(r.getLong("id"),r.getInt("version_no"),r.getObject("previous_version_id",Long.class),
                        r.getLong("editor_user_id"),r.getString("status"),r.getString("template_version"),JsonUtils.parseObject(r.getString("data"),Snapshot.class)),
                version==null ? new Object[]{access.tenant(),review} : new Object[]{access.tenant(),review,version});
        if (version!=null) check(!rows.isEmpty(),"版本不存在");
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Detail detail(long id, Long versionId, Long draftId) {
        var r = read(id,false);
        if (versionId!=null || "VOID".equals(r.status())) access.require("review:history");
        var v = load(id,draftId!=null ? draftId : versionId!=null ? versionId : r.current());
        check(v!=null,"找不到编辑稿");
        if ("EDITING".equals(v.status())) {
            check(versionId==null && v.editor()==access.actor(),"编辑稿仅编辑人可见");
        } else check(draftId==null,"该编辑稿已经失效");
        return new Detail(r,v);
    }

    public List<ReviewDiff.Change> diff(long id, Long versionId, Long draftId) {
        access.require(draftId==null ? "review:history" : "review:revise");
        var v = detail(id,versionId,draftId).version();
        return ReviewDiff.display(v.previous()==null ? null : load(id,v.previous()).snapshot(),v.snapshot());
    }

    public List<Map<String,Object>> history(long id, int pageNo, int pageSize) {
        var r = read(id,false);
        access.require("review:history");
        check(pageNo>=1 && pageSize>0 && pageSize<=100,"分页参数错误");
        return db.queryForList("""
                SELECT e.id,e.action,e.operator_name AS "operatorName",e.create_time AS "createdAt",
                       e.reason,v.version_no AS "versionNo",v.id AS "versionId"
                FROM quality_review_event e LEFT JOIN quality_review_version v
                 ON v.id=e.version_id AND v.tenant_id=e.tenant_id AND v.review_id=e.review_id
                   AND e.action IN ('确认','修改生效')
                WHERE e.tenant_id=? AND (e.review_id=? OR (e.project_id=? AND e.action='更正平台'))
                ORDER BY e.id DESC LIMIT ? OFFSET ?
                """,access.tenant(),id,r.project(),pageSize,(long)(pageNo-1)*pageSize);
    }

    public Map<String,Object> options(String keyword,int pageNo,int pageSize) {
        if (!access.can("review:query")) access.require("statistics:query");
        var page = projects.search(keyword,pageNo,pageSize);
        var ids = page.getList().stream().map(ReagentItemApi.Item::id).toList();
        // P001..P999 are assigned on first confirmation. Editing or replying to an
        // older report must not make it the newest report for the project.
        var defaults=ids.isEmpty()? List.of() : db.queryForList("""
                SELECT DISTINCT ON (r.project_id) r.project_id AS "projectId",
                       v.data#>>'{form,platformCode}' AS "platformCode"
                FROM quality_review r JOIN quality_review_version v
                  ON v.tenant_id=r.tenant_id AND v.review_id=r.id AND v.id=r.current_version_id
                WHERE r.tenant_id=? AND r.status='CONFIRMED' AND r.deleted=0 AND v.status='EFFECTIVE'
                  AND r.project_id IN (
                """+String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY r.project_id, right(r.report_no,3) DESC, r.id DESC",
                Stream.concat(Stream.of(access.tenant()),ids.stream()).toArray());
        return Map.of("list",page.getList(),"total",page.getTotal(),"defaults",defaults);
    }

    private String platform(String code) {
        return dictionaries.getDictDataList("quality_platform").stream()
                .filter(x -> Objects.equals(x.getValue(),code) && Objects.equals(x.getStatus(),0))
                .map(x -> x.getLabel()).findFirst().orElseThrow(() -> invalidParamException("平台不存在或已停用"));
    }

    private String name(Long id) {
        if (id==null) return null;
        var u=users.getUser(id);
        check(u!=null && Objects.equals(u.getStatus(),0),"人员不存在或已停用");
        return u.getNickname();
    }

    private Snapshot snapshot(ReviewForm f) {
        check(f!=null,"表单不能为空");
        f.validate();
        var response=f.response();
        if(response!=null) {
            List<Long> ids=response.required() && response.userIds()!=null
                    ? response.userIds().stream().distinct().toList() : List.of();
            check(ids.stream().allMatch(id->id!=null && id>0),"请选择有效回复人");
            String names=String.join("、",ids.stream().map(this::name).toList());
            // QC can prefill text, but only the reply endpoint can sign a response.
            f=f.withResponse(new Response(response.required(),ids,null,false,names,null,null,null));
        }
        var p=f.projectId()==null?null:projects.get(f.projectId());
        check(f.projectId()==null || p!=null && Objects.equals(p.status(),0) && filled(p.baseId()),"项目不存在或已停用");
        String label=filled(f.platformCode()) ? platform(f.platformCode()) : null;
        date(f.dueDate());
        return new Snapshot(f,p==null?null:p.baseId(),p==null?null:p.cityId(),label,name(f.sdUserId()),name(f.qcUserId()));
    }

    private static Date date(String value) {
        if (!filled(value)) return null;
        try { return Date.valueOf(LocalDate.parse(value)); }
        catch (RuntimeException e) { throw invalidParamException("日期格式应为 yyyy-MM-dd"); }
    }

    @Transactional(rollbackFor=Exception.class)
    public Result write(String action, Command c) {
        access.require("review:query");
        check(c.requestId()!=null,"缺少请求标识");
        long t=access.tenant(), u=access.actor();
        String digest=DigestUtils.md5DigestAsHex(JsonUtils.toJsonString(c).getBytes(StandardCharsets.UTF_8));
        int inserted=db.update("""
                INSERT INTO quality_request(tenant_id,actor,action,request_id,digest) VALUES (?,?,?,?,?)
                ON CONFLICT DO NOTHING
                """,t,u,action,c.requestId(),digest);
        if (inserted==0) {
            var saved=db.queryForMap("SELECT digest,result FROM quality_request WHERE tenant_id=? AND actor=? AND action=? AND request_id=?",
                    t,u,action,c.requestId());
            check(digest.equals(saved.get("digest")),"请求标识已被使用");
            var prior=JsonUtils.parseObject(saved.get("result").toString(),Result.class);
            if(prior.reviewId()!=null && !"discard-draft".equals(action)) read(prior.reviewId(),false);
            return prior;
        }
        Result result;
        if ("save-draft".equals(action) && c.reviewId()==null) {
            access.require("review:create");
            Long id=db.queryForObject("INSERT INTO quality_review(tenant_id,owner_user_id) VALUES (?,?) RETURNING id",Long.class,t,u);
            result=save(new Review(id,u,null,null,"DRAFT",null,0),null,snapshot(c.form()),"新建草稿");
        } else {
            check(c.reviewId()!=null,"缺少报告 ID");
            Review r=read(c.reviewId(),true);
            check(Objects.equals(c.lockVersion(),r.lockVersion()),"记录已变化，请重新加载，当前输入尚未提交");
            check(!r.status().equals("VOID"),"已作废报告只读");
            result=modify(action,c,r,load(r.id(),null));
        }
        db.update("UPDATE quality_request SET result=?::jsonb WHERE tenant_id=? AND actor=? AND action=? AND request_id=?",
                JsonUtils.toJsonString(result),t,u,action,c.requestId());
        return result;
    }

    private Result modify(String action,Command c,Review r,Version draft) {
        long t=access.tenant();
        boolean revision=r.current()!=null;
        if ("update-confirmed".equals(action)) {
            access.require("review:revise");
            access.require("review:confirm");
            check(revision && Objects.equals(r.current(),c.versionId()),"请刷新后修改当前版本");
            check(draft==null ? c.draftId()==null : draft.editor()==access.actor()
                    && Objects.equals(c.draftId(),draft.id()) && Objects.equals(draft.previous(),r.current()),"编辑稿已变化");
            var data=snapshot(c.form());
            check(Objects.equals(r.project(),data.form().projectId()),"已确认报告不可更换项目");
            long id=storeDraft(r,draft,data);
            return confirm(c,r,load(r.id(),id),true);
        }
        if ("revise".equals(action)) {
            access.require("review:revise");
            check(revision && Objects.equals(r.current(),c.versionId()),"请刷新后选择当前生效版本");
            if (draft!=null) {
                check(draft.editor()==access.actor(),"其他人员正在修改");
                return new Result(r.id(),draft.id(),r.lockVersion(),r.current(),null,r.reportNo());
            }
            var base=load(r.id(),r.current()).snapshot();
            return save(r,null,base,"开始修改");
        }
        if ("void".equals(action)) {
            access.require("review:void");
            check(revision && draft==null && filled(c.reason()),"请先取消修订稿并填写作废原因");
            db.update("""
                    UPDATE quality_review SET status='VOID',void_time=now(),void_user_id=?,void_reason=?,
                    lock_version=lock_version+1,update_time=now() WHERE tenant_id=? AND id=?
                    """,access.actor(),c.reason(),t,r.id());
            access.log("作废",r.project(),r.id(),r.current(),c.reason());
            return new Result(r.id(),null,r.lockVersion()+1,r.current(),null,r.reportNo());
        }
        check(draft!=null && Objects.equals(c.draftId(),draft.id()) && Objects.equals(draft.previous(),r.current()),"编辑稿已变化");
        if ("discard-draft".equals(action)) {
            access.require(revision ? "review:revise":"review:delete");
            if(draft.editor()!=access.actor()) check(access.all("review") && filled(c.reason()),"代取消须填写原因");
            db.update("UPDATE quality_review_version SET status='DISCARDED' WHERE tenant_id=? AND id=?",t,draft.id());
            db.update("UPDATE quality_review SET deleted=?,lock_version=lock_version+1,update_time=now() WHERE tenant_id=? AND id=?",
                    revision ? 0:1,t,r.id());
            access.log(revision?"取消修改":"删除草稿",r.project(),r.id(),draft.id(),c.reason());
            return new Result(r.id(),null,r.lockVersion()+1,r.current(),null,r.reportNo());
        }
        check(draft.editor()==access.actor(),"仅编辑本人可保存");
        if(revision) access.require("review:revise");
        if ("save-draft".equals(action)) {
            if(!revision) access.require("review:update");
            var data=snapshot(c.form());
            check(!revision || Objects.equals(r.project(),data.form().projectId()),"已确认报告不可更换项目");
            return save(r,draft,data,"保存草稿");
        }
        check("confirm".equals(action),"未知操作");
        access.require("review:confirm");
        return confirm(c,r,draft,false);
    }

    private long storeDraft(Review r,Version draft,Snapshot data) {
        long t=access.tenant();
        ReviewForm f=data.form();
        Long v=draft==null ? db.queryForObject("""
                INSERT INTO quality_review_version(tenant_id,review_id,previous_version_id,editor_user_id,data)
                VALUES (?,?,?,?,'{}') RETURNING id
                """,Long.class,t,r.id(),r.current(),access.actor()) : draft.id();
        db.update("""
                UPDATE quality_review_version SET data=?::jsonb,review_date=?,sent_date=?,sd_user_id=?,qc_user_id=?
                WHERE tenant_id=? AND id=? AND status='EDITING'
                """,JsonUtils.toJsonString(data),date(f.reviewDate()),date(f.sentDate()),f.sdUserId(),f.qcUserId(),t,v);
        return v;
    }

    private Result save(Review r,Version draft,Snapshot data,String action) {
        long t=access.tenant();
        var f=data.form();
        long v=storeDraft(r,draft,data);
        db.update("UPDATE quality_review SET project_id=?,lock_version=lock_version+1,update_time=now() WHERE tenant_id=? AND id=?",
                f.projectId(),t,r.id());
        access.log(action,f.projectId(),r.id(),v,null);
        return new Result(r.id(),v,r.lockVersion()+1,r.current(),null,r.reportNo());
    }

    private Result confirm(Command c,Review r,Version draft,boolean direct) {
        long t=access.tenant();
        var data=snapshot(draft.snapshot().form());
        var f=data.form();
        var previous=r.current()==null ? null : load(r.id(),r.current());
        if(previous!=null) {
            if(!direct) check(filled(c.reason()),"请填写修改原因");
            check(Objects.equals(r.project(),f.projectId()) && previous.snapshot().baseId().equals(data.baseId()),"项目编号不可变更");
        }
        check(Objects.equals(data.baseId(),draft.snapshot().baseId()),"项目号已变更，请重新核对");
        if (previous == null) {
            check(!projects.hasOtherActiveProject(r.project(),data.baseId()),
                    "项目号 " + data.baseId() + " 对应多个启用项目，请先核对基础数据");
        }
        String no=previous==null ? numbers.issueScopedByCode("QC_REVIEW_REPORT",r.project().toString(),data.baseId()+"/QC/P",r.id()) : r.reportNo();
        var response=f.response();
        var old=previous==null ? null : previous.snapshot().form().response();
        check(old==null || !f.hasFinding() || response!=null,"请刷新页面后修改报告回复");
        if(response!=null && response.required() && old!=null && old.submitted()
                && previous.snapshot().form().sameReplyContent(f)) {
            data=withResponse(data,new Response(true,response.userIds(),null,true,response.names(),
                    old.authorId(),old.author(),old.answeredAt()));
        }
        if(previous!=null) check(!ReviewDiff.compare(previous.snapshot().form(),data.form()).isEmpty(),"内容未修改");
        return publish(r,draft.id(),previous,data,no,c.reason());
    }

    private Response signed(Response response) {
        return new Response(true,response.userIds(),null,true,response.names(),access.actor(),name(access.actor()),
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
    }

    private static Snapshot withResponse(Snapshot base,Response response) {
        return new Snapshot(base.form().withResponse(response),base.baseId(),base.cityId(),base.platformName(),base.sdName(),base.qcName());
    }

    private Result publish(Review r,long versionId,Version previous,Snapshot data,String no,String reason) {
        long t=access.tenant();
        var f=data.form();
        int version=previous==null ? 1 : previous.number()+1;
        if(previous!=null) db.update("UPDATE quality_review_version SET status='SUPERSEDED' WHERE tenant_id=? AND id=?",t,r.current());
        db.update("""
                UPDATE quality_review_version SET status='EFFECTIVE',data=?::jsonb,version_no=?,reason=?,confirmed_at=now(),
                 confirmed_by=? WHERE tenant_id=? AND id=?
                """,JsonUtils.toJsonString(data),version,reason,access.actor(),t,versionId);
        // Immutable rows for aggregation, materialized only when a version takes effect.
        Map<UUID,Long> refs=new HashMap<>();
        for (Item row:f.items()) {
            refs.put(row.itemKey(),db.queryForObject("""
                    INSERT INTO quality_review_item(tenant_id,version_id,item_key,item_type,content,sort_no)
                    VALUES(?,?,?,?,?,?) RETURNING id
                    """,Long.class,t,versionId,row.itemKey(),row.itemType(),row.content(),refs.size()+1));
        }
        int i=0;
        for(Finding row:f.findings()) db.update("""
                INSERT INTO quality_finding(tenant_id,version_id,item_id,finding_no,finding_key,finding_type,description,reply)
                VALUES(?,?,?,?,?,?,?,?)
                """,t,versionId,refs.get(row.itemKey()),++i,row.findingKey(),row.findingType(),row.description(),row.reply());
        db.update("""
                UPDATE quality_review SET report_no=?,current_version_id=?,status='CONFIRMED',lock_version=lock_version+1,
                 update_time=now() WHERE tenant_id=? AND id=?
                """,no,versionId,t,r.id());
        access.log(previous==null?"确认":"修改生效",r.project(),r.id(),versionId,reason);
        return new Result(r.id(),null,r.lockVersion()+1,versionId,version,no);
    }

    private Detail assigned(long id,boolean lock) {
        access.require("reply:query");
        var r=lookup(id,lock);
        if(!"CONFIRMED".equals(r.status()) || r.current()==null) throw new AccessDeniedException("报告不可回复");
        var version=load(id,r.current());
        var response=version.snapshot().form().response();
        if(response==null || !response.required() || !response.userIds().contains(access.actor()))
            throw new AccessDeniedException("仅指定回复人可访问");
        return new Detail(r,version);
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Detail replyDetail(long id) {
        return assigned(id,false);
    }

    @Transactional(rollbackFor=Exception.class)
    public Result answer(Answer command) {
        access.require("reply:submit");
        var detail=assigned(command.reviewId(),true);
        var r=detail.review();
        check(command.lockVersion()==r.lockVersion(),"报告或回复已更新，请重新打开后核对");
        check(load(r.id(),null)==null,"报告存在旧版编辑稿，请联系 QC 先保存修改");
        var before=detail.version();
        var old=before.snapshot().form().response();
        var base=before.snapshot();
        var form=base.form();
        check(command.replies()!=null && command.replies().size()==form.findings().size(),"请核对报告中的发现项");
        Map<UUID,String> replies=new HashMap<>();
        for(var entry:command.replies()) {
            check(entry!=null && entry.findingKey()!=null && !replies.containsKey(entry.findingKey()),"发现项标识重复或为空");
            check(entry.reply()==null || entry.reply().length()<=32767,"回复超过 Excel 单元格长度上限");
            replies.put(entry.findingKey(),entry.reply());
        }
        // Only the reply is client-editable. Always rebuild from the locked version.
        List<Finding> lines=new ArrayList<>();
        for(var item:form.findings()) {
            check(replies.containsKey(item.findingKey()),"发现项已变化，请重新打开报告");
            lines.add(new Finding(item.findingKey(),item.itemKey(),item.findingType(),item.description(),replies.get(item.findingKey())));
        }
        var updated=form.withFindings(lines);
        check(!updated.repliesByKey().isEmpty(),"请至少填写一条发现项回复");
        check(!old.submitted() || !updated.repliesByKey().equals(form.repliesByKey()),"回复内容没有变化");
        var data=new Snapshot(updated.withResponse(signed(old)),base.baseId(),base.cityId(),base.platformName(),base.sdName(),base.qcName());
        long versionId=storeDraft(r,null,data);
        return publish(r,versionId,before,data,r.reportNo(),old.submitted()?"修改报告回复":"提交报告回复");
    }
}
