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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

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
    public record Version(long id, int number, Long previous, long editor, String status, Snapshot snapshot) {}
    public record Detail(Review review, Version version) {}

    public Review read(long id, boolean lock) {
        access.require("review:query");
        var rows = db.query("""
                SELECT * FROM quality_review WHERE tenant_id=? AND id=? AND deleted=0
                """ + (lock ? " FOR UPDATE" : ""), (r,n) -> new Review(id,r.getLong("owner_user_id"),
                r.getObject("project_id",Long.class),r.getString("report_no"),r.getString("status"),
                r.getObject("current_version_id",Long.class),r.getInt("lock_version")),access.tenant(),id);
        if (rows.isEmpty() || rows.get(0).owner()!=access.actor() && !access.all("review"))
            throw new AccessDeniedException("报告不存在或无访问权限");
        return rows.get(0);
    }

    private Version load(long review, Long version) {
        var rows = db.query("""
                SELECT * FROM quality_review_version WHERE tenant_id=? AND review_id=?
                """ + (version==null ? " AND status='EDITING'" : " AND id=? AND status<>'DISCARDED'"),
                (r,n) -> new Version(r.getLong("id"),r.getInt("version_no"),r.getObject("previous_version_id",Long.class),
                        r.getLong("editor_user_id"),r.getString("status"),JsonUtils.parseObject(r.getString("data"),Snapshot.class)),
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
        var bindings = ids.isEmpty()? List.of() : db.queryForList("""
                SELECT project_id AS "projectId",platform_code AS "platformCode",platform_name AS "platformName",
                     lock_version AS "lockVersion" FROM quality_project_platform WHERE tenant_id=? AND project_id IN (
                """+ String.join(",",Collections.nCopies(ids.size(),"?"))+")",
                java.util.stream.Stream.concat(java.util.stream.Stream.of(access.tenant()),ids.stream()).toArray());
        return Map.of("list",page.getList(),"total",page.getTotal(),"bindings",bindings);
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

    private Snapshot snapshot(ReviewForm f,boolean confirm) {
        check(f!=null,"表单不能为空");
        f.validate(confirm);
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
        if ("correct-platform".equals(action)) result=correct(c);
        else if ("save-draft".equals(action) && c.reviewId()==null) {
            access.require("review:create");
            Long id=db.queryForObject("INSERT INTO quality_review(tenant_id,owner_user_id) VALUES (?,?) RETURNING id",Long.class,t,u);
            result=save(new Review(id,u,null,null,"DRAFT",null,0),null,snapshot(c.form(),false),"新建草稿");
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
            var data=snapshot(c.form(),true);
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
            String code=db.queryForObject("SELECT platform_code FROM quality_project_platform WHERE tenant_id=? AND project_id=?",
                    String.class,t,r.project());
            var f=base.form();
            var copy=new ReviewForm(f.projectId(),code,f.sdUserId(),f.qcUserId(),f.reviewDate(),f.sentDate(),f.dueDate(),
                    f.submittedOnTime(),f.submitReason(),f.reviewedOnTime(),f.reviewReason(),f.pagesMatch(),f.pagesReason(),
                    f.hasFinding(),f.items(),f.findings());
            return save(r,null,new Snapshot(copy,base.baseId(),base.cityId(),platform(code),base.sdName(),base.qcName()),"开始修改");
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
            var data=snapshot(c.form(),false);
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
        var data=snapshot(draft.snapshot().form(),true);
        var f=data.form();
        var previous=r.current()==null ? null : load(r.id(),r.current());
        if(previous!=null) {
            if(!direct) check(filled(c.reason()),"请填写修改原因");
            check(!ReviewDiff.compare(previous.snapshot().form(),f).isEmpty(),"内容未修改");
            check(Objects.equals(r.project(),f.projectId()) && previous.snapshot().baseId().equals(data.baseId()),"项目编号不可变更");
        }
        check(Objects.equals(data.baseId(),draft.snapshot().baseId()),"项目号已变更，请重新核对");
        db.update("""
                INSERT INTO quality_project_platform(tenant_id,project_id,platform_code,platform_name)
                VALUES (?,?,?,?) ON CONFLICT DO NOTHING
                """,t,r.project(),f.platformCode(),data.platformName());
        String bound=db.queryForObject("SELECT platform_code FROM quality_project_platform WHERE tenant_id=? AND project_id=? FOR UPDATE",
                String.class,t,r.project());
        check(f.platformCode().equals(bound),"项目已绑定其他平台，请重新核对");
        String no=previous==null ? numbers.issueScopedByCode("QC_REVIEW_REPORT",r.project().toString(),data.baseId()+"/QC/P",r.id()) : r.reportNo();
        int version=previous==null ? 1 : previous.number()+1;
        if(previous!=null) db.update("UPDATE quality_review_version SET status='SUPERSEDED' WHERE tenant_id=? AND id=?",t,r.current());
        db.update("""
                UPDATE quality_review_version SET status='EFFECTIVE',data=?::jsonb,version_no=?,reason=?,confirmed_at=now(),
                 confirmed_by=? WHERE tenant_id=? AND id=?
                """,JsonUtils.toJsonString(data),version,c.reason(),access.actor(),t,draft.id());
        // Immutable rows for aggregation, materialized only when a version takes effect.
        Map<UUID,Long> refs=new HashMap<>();
        for (Item row:f.items()) {
            refs.put(row.itemKey(),db.queryForObject("""
                    INSERT INTO quality_review_item(tenant_id,version_id,item_key,item_type,content,sort_no)
                    VALUES(?,?,?,?,?,?) RETURNING id
                    """,Long.class,t,draft.id(),row.itemKey(),row.itemType(),row.content(),refs.size()+1));
        }
        int i=0;
        for(Finding row:f.findings()) db.update("""
                INSERT INTO quality_finding(tenant_id,version_id,item_id,finding_no,finding_key,finding_type,description,reply)
                VALUES(?,?,?,?,?,?,?,?)
                """,t,draft.id(),refs.get(row.itemKey()),++i,row.findingKey(),row.findingType(),row.description(),row.reply());
        db.update("""
                UPDATE quality_review SET report_no=?,current_version_id=?,status='CONFIRMED',lock_version=lock_version+1,
                 update_time=now() WHERE tenant_id=? AND id=?
                """,no,draft.id(),t,r.id());
        access.log(previous==null?"确认":"修改生效",r.project(),r.id(),draft.id(),c.reason());
        return new Result(r.id(),null,r.lockVersion()+1,draft.id(),version,no);
    }

    public Map<String,Object> impact(long projectId) {
        access.require("review:correct-platform");
        if(!access.all("review")) throw new AccessDeniedException("需要全范围权限");
        var rows=db.queryForList("""
                SELECT p.platform_code AS "platformCode", p.platform_name AS "platformName",p.lock_version AS "lockVersion",
                 count(v.id) AS total,min(v.sent_date) AS first,max(v.sent_date) AS last
                FROM quality_project_platform p LEFT JOIN quality_review r ON r.tenant_id=p.tenant_id AND r.project_id=p.project_id
                 LEFT JOIN quality_review_version v ON v.id=r.current_version_id AND v.tenant_id=p.tenant_id
                WHERE p.tenant_id=? AND p.project_id=? GROUP BY p.platform_code,p.platform_name,p.lock_version
                """,access.tenant(),projectId);
        check(!rows.isEmpty(),"尚未绑定平台");
        return rows.get(0);
    }

    private Result correct(Command c) {
        check(c.projectId()!=null && filled(c.reason()),"缺少项目或原因");
        var old=impact(c.projectId());
        String label=platform(c.platformCode());
        check(!Objects.equals(old.get("platformCode"),c.platformCode()),"平台没有变化");
        int updated=db.update("""
                UPDATE quality_project_platform SET platform_code=?,platform_name=?,lock_version=lock_version+1
                WHERE tenant_id=? AND project_id=? AND lock_version=?
                """,c.platformCode(),label,access.tenant(),c.projectId(),c.lockVersion());
        check(updated==1,"平台已变化，请重新核对");
        access.log("更正平台",c.projectId(),null,null,old.get("platformName")+" → "+label+"："+c.reason());
        return new Result(null,null,c.lockVersion()+1,null,null,null);
    }
}
