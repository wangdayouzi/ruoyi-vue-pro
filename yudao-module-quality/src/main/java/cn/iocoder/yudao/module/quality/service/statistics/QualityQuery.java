package cn.iocoder.yudao.module.quality.service.statistics;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
public class QualityQuery {
    private final QualityAccess access;
    private final JdbcTemplate db;

    @Data
    public static class Filter {
        public LocalDate startDate,endDate;
        public Long projectId,sdUserId,qcUserId,replyUserId;
        public String replyStatus,baseId,dueDate;
        public Boolean overdue;
        public String platformCode,status,reportNo,keyword,findingType,sheets;
        public String groupBy="PLATFORM_PROJECT",kind="FINDING",mode="FULL";
        public List<String> selectedFindings;
        public Boolean hasFinding;
        public boolean mineDraft;
        public boolean includeTrend = true;
        public int pageNo=1,pageSize=20;
    }
    private record Sql(String text,List<Object> args) {}

    // One row per review. Draft fields never participate in the statistical dataset.
    private Sql base(Filter f,boolean stats) {
        return base(f,stats,false);
    }

    private Sql base(Filter f,boolean stats,boolean inbox) {
        String area=inbox?"reply":stats?"statistics":"review";
        access.require(area+":query");
        List<Object> args=new ArrayList<>();
        StringBuilder sql=new StringBuilder("""
                WITH selected AS (
                SELECT r.id AS "reviewId",r.report_no AS "reportNo",r.project_id AS "projectId",r.status,
                 r.lock_version AS "lockVersion",r.owner_user_id AS "ownerId",v.id AS "versionId",v.version_no AS "versionNo",
                 v.sent_date::text AS "sentDate",v.review_date::text AS "reviewDate",
                 v.sd_user_id AS "sdUserId",v.qc_user_id AS "qcUserId",v.data->>'sdName' AS "sdName",
                 v.data->>'qcName' AS "qcName",v.data->>'baseId' AS "baseId",
                 v.data#>>'{form,platformCode}' AS "platformCode",
                 coalesce(v.data->>'platformName','未分类') AS "platformName",
                 jsonb_array_length(v.data#>'{form,findings}') AS "findingCount",
                 (SELECT string_agg(DISTINCT x->>'itemType',',') FROM jsonb_array_elements(v.data#>'{form,items}') x) AS "itemTypes",
                 a.state AS "replyStatus",a.due AS "dueDate",
                 coalesce(a.state='待回复' AND a.due<current_date::text,false) AS overdue,
                 v.data#>>'{form,response,names}' AS "replyNames",
                 v.data#>>'{form,response,author}' AS "replyAuthor",
                 v.data#>>'{form,response,answeredAt}' AS "answeredAt",
                 v.data#>>'{form,response,text}' AS "legacyReply",
                 d.id AS "draftId",d.editor_user_id AS "editorId",r.tenant_id
                FROM quality_review r
                LEFT JOIN quality_review_version d ON d.tenant_id=r.tenant_id AND d.review_id=r.id AND d.status='EDITING'
                JOIN quality_review_version v ON v.tenant_id=r.tenant_id AND v.review_id=r.id AND v.id=coalesce(r.current_version_id,d.id)
                CROSS JOIN LATERAL (
                  SELECT v.data#>>'{form,dueDate}' AS due,
                    CASE WHEN r.status<>'CONFIRMED' THEN NULL
                      WHEN v.data#>>'{form,hasFinding}' IS DISTINCT FROM 'true' OR v.data#>>'{form,response,required}'='false' THEN '无需回复'
                      WHEN v.data#>>'{form,response,required}' IS NULL THEN '历史未派发'
                      WHEN v.data#>>'{form,response,submitted}'='true' THEN '已回复'
                      ELSE '待回复' END AS state
                ) a
                WHERE r.tenant_id=? AND r.deleted=0
                """);
        args.add(access.tenant());
        if(inbox) {
            sql.append(" AND r.status='CONFIRMED' AND v.status='EFFECTIVE' AND a.state IN ('待回复','已回复') AND (v.data#>'{form,response,userIds}') @> jsonb_build_array(?::bigint)");
            args.add(access.actor());
        } else if(!access.all(area)) {sql.append(" AND r.owner_user_id=?");args.add(access.actor());}
        if(filled(f.baseId)) {sql.append(" AND v.data->>'baseId' ILIKE ?");args.add("%"+f.baseId.trim()+"%");}
        if(filled(f.dueDate)) {sql.append(" AND a.due=?");args.add(f.dueDate);}
        if(filled(f.replyStatus)) {sql.append(" AND a.state=?");args.add(f.replyStatus);}
        if(f.replyUserId!=null) {sql.append(" AND (v.data#>'{form,response,userIds}') @> jsonb_build_array(?::bigint)");args.add(f.replyUserId);}
        if(f.overdue!=null) {sql.append(" AND coalesce(a.state='待回复' AND a.due<current_date::text,false)=?");args.add(f.overdue);}
        if(stats) {
            check(f.startDate!=null && f.endDate!=null && !f.endDate.isBefore(f.startDate),"请选择统计起止日期");
            sql.append(" AND r.status='CONFIRMED' AND v.status='EFFECTIVE'");
        } else {
            if(f.mineDraft) {sql.append(" AND d.editor_user_id=?");args.add(access.actor());}
            if(filled(f.status)) {sql.append(" AND r.status=?");args.add(f.status);}
            if(filled(f.reportNo)) {sql.append(" AND r.report_no ILIKE ?");args.add("%"+f.reportNo.trim()+"%");}
            if(f.hasFinding!=null){sql.append(" AND (v.data#>>'{form,hasFinding}')::boolean=?");args.add(f.hasFinding);}
        }
        if(stats || !f.mineDraft) {
            if(f.startDate!=null) {sql.append(" AND v.sent_date>=?");args.add(f.startDate);}
            if(f.endDate!=null) {sql.append(" AND v.sent_date<=?");args.add(f.endDate);}
        }
        if(f.projectId!=null) {sql.append(" AND r.project_id=?");args.add(f.projectId);}
        if(f.sdUserId!=null) {sql.append(" AND v.sd_user_id=?");args.add(f.sdUserId);}
        if(f.qcUserId!=null) {sql.append(" AND v.qc_user_id=?");args.add(f.qcUserId);}
        if(filled(f.platformCode)) {
            sql.append(" AND v.data#>>'{form,platformCode}'=?");args.add(f.platformCode);
        }
        return new Sql(sql.append(") ").toString(),args);
    }

    private static final String ORDER=" ORDER BY \"sentDate\" DESC NULLS LAST,\"reviewId\" DESC";
    private PageResult<Map<String,Object>> page(Sql sql,String select,String order,Filter f) {
        check(f.pageNo>0 && f.pageSize>0 && f.pageSize<=100,"分页参数错误");
        long total=db.queryForObject(sql.text+"SELECT count(*) FROM ("+select+") q",Long.class,sql.args.toArray());
        var list=db.queryForList(sql.text+select+order+" LIMIT "+f.pageSize+" OFFSET "+(long)(f.pageNo-1)*f.pageSize,sql.args.toArray());
        return new PageResult<>(list,total);
    }

    public PageResult<Map<String,Object>> replies(Filter f) {
        return page(base(f,false,true),"""
                SELECT "reviewId","reportNo","baseId","platformName","sdName","qcName","sentDate","dueDate",
                       "replyStatus","replyNames","replyAuthor","answeredAt",overdue,"findingCount" FROM selected
                ""","""
                ORDER BY ("replyStatus"='待回复') DESC, overdue DESC,
                         CASE WHEN "replyStatus"='待回复' THEN "dueDate" END ASC NULLS LAST,
                         "answeredAt" DESC NULLS LAST, "reviewId" DESC
                """,f);
    }

    public PageResult<Map<String,Object>> reviews(Filter f) {
        var result=page(base(f,false),"SELECT * FROM selected",ORDER,f);
        long actor=access.actor();
        Set<String> permissions=new HashSet<>();
        for(String key:List.of("update","delete","confirm","revise","history","void","download"))
            if(access.can("review:"+key)) permissions.add(key);
        boolean manager=access.all("review");
        for(var row:result.getList()) {
            Set<String> actions=new HashSet<>(permissions);
            boolean draft="DRAFT".equals(row.get("status")),editing=row.get("draftId")!=null;
            boolean own=Objects.equals(row.get("editorId"),actor);
            if(draft) actions.retainAll(Set.of("update","delete","confirm"));
            else actions.removeAll(Set.of("update","delete"));
            if(!own && editing) {
                actions.removeAll(Set.of("update","revise","confirm"));
                if(!manager) actions.remove("delete");
                if(manager && !draft && permissions.contains("revise")) actions.add("discard");
            }
            if(own && editing && !draft && permissions.contains("revise")) actions.add("discard");
            if(editing) actions.remove("void");
            if("VOID".equals(row.get("status"))) actions.retainAll(Set.of("history"));
            row.remove("tenant_id");
            row.put("allowedActions",actions);
        }
        return result;
    }

    private static final String FACTS="""
            , facts AS (
             SELECT s.*, counts.*, items.*
             FROM selected s
             CROSS JOIN LATERAL (
                SELECT count(*) FILTER(WHERE finding_type='DTS') AS "dtsCount",
                 count(*) FILTER(WHERE finding_type='REPORT') AS "reportFindingCount",
                 count(*) FILTER(WHERE finding_type='OTHER') AS "otherCount"
                FROM quality_finding WHERE tenant_id=s.tenant_id AND version_id=s."versionId"
             ) counts
             CROSS JOIN LATERAL (
                SELECT bool_or(item_type='DTS') AS dts, bool_or(item_type='REPORT') AS rep,
                  bool_or(item_type='FOLDER') AS folder, bool_or(item_type='OTHER') AS other
                FROM quality_review_item WHERE tenant_id=s.tenant_id AND version_id=s."versionId"
             ) items
            )
            """;
    private static final String METRICS="""
            count(*) FILTER(WHERE "replyStatus"='待回复') AS "pendingCount",
            count(*) FILTER(WHERE "replyStatus"='已回复') AS "answeredCount",
            count(*) FILTER(WHERE "replyStatus"='无需回复') AS "exemptCount",
            count(*) FILTER(WHERE overdue) AS "overdueCount",
            count(*) AS "reportCount",count(*) FILTER(WHERE "findingCount">0) AS "withFindingCount",
            count(DISTINCT "projectId") AS "projectCount",coalesce(sum("findingCount"),0) AS "findingCount",
            coalesce(sum("dtsCount"),0) AS "dtsCount",coalesce(sum("reportFindingCount"),0) AS "reportFindingCount",
            coalesce(sum("otherCount"),0) AS "otherCount",
            count(*) FILTER(WHERE dts) AS "dtsReports", count(*) FILTER(WHERE rep) AS "reportReports",
            count(*) FILTER(WHERE folder) AS "folderReports",count(*) FILTER(WHERE other) AS "otherOnlyReports",
            count(*) FILTER(WHERE folder OR other) AS "otherReports",
            count(*) FILTER(WHERE "dtsCount">0) AS "dtsWith", count(*) FILTER(WHERE "reportFindingCount">0) AS "reportWith",
            count(*) FILTER(WHERE "otherCount">0) AS "otherWith"
            """;

    private List<Map<String,Object>> aggregate(Sql sql,String key,String label) {
        String part=key.isEmpty()?"":key+" AS \"groupKey\",max("+label+") AS label,";
        return db.queryForList(sql.text+FACTS+" SELECT "+part+METRICS+" FROM facts "+
                (key.isEmpty()?"":" GROUP BY 1 ORDER BY \"findingCount\" DESC,1"),sql.args.toArray());
    }

    public Map<String,Object> summary(Filter f) {
        Sql sql=base(f,true);
        var totals=aggregate(sql,"","").get(0);
        var groups=switch(f.groupBy) {
            case "PLATFORM_PROJECT" -> aggregate(sql,"\"platformCode\"","\"platformName\"");
            case "PROJECT" -> aggregate(sql,"\"projectId\"","\"baseId\"");
            case "SD" -> aggregate(sql,"\"sdUserId\"","\"sdName\"");
            case "QC" -> aggregate(sql,"\"qcUserId\"","\"qcName\"");
            case "MONTH" -> aggregate(sql,"left(\"sentDate\",7)","left(\"sentDate\",7)");
            default -> throw new IllegalArgumentException("无效分组");
        };
        if("PLATFORM_PROJECT".equals(f.groupBy)) {
            var children=db.queryForList(sql.text+FACTS+"""
                    SELECT "projectId" AS "groupKey","platformCode",max("baseId") AS label,
                    """+METRICS+" FROM facts GROUP BY 1,2 ORDER BY \"findingCount\" DESC,1",sql.args.toArray());
            for(var g:groups) g.put("children",children.stream().filter(x->Objects.equals(x.get("platformCode"),g.get("groupKey"))).toList());
        }
        if (!f.includeTrend) return Map.of("totals",totals,"groups",groups,"itemTotals",totals);
        boolean days=YearMonth.from(f.startDate).equals(YearMonth.from(f.endDate));
        String time=days?"\"sentDate\"":"left(\"sentDate\",7)";
        Map<Object,Map<String,Object>> byTime=new HashMap<>();
        for(var row:aggregate(sql,time,time)) byTime.put(row.get("groupKey"),row);
        List<Map<String,Object>> trend=new ArrayList<>();
        for(var cursor=f.startDate;!cursor.isAfter(f.endDate);cursor=days?cursor.plusDays(1):cursor.withDayOfMonth(1).plusMonths(1)) {
            String key=days?cursor.toString():YearMonth.from(cursor).toString();
            var point=byTime.getOrDefault(key,new HashMap<>(Map.of("label",key,"dtsCount",0,"reportFindingCount",0,"otherCount",0)));
            var end=days?cursor:YearMonth.from(cursor).atEndOfMonth();
            point.put("startDate",cursor.toString());
            point.put("endDate",(end.isAfter(f.endDate)?f.endDate:end).toString());
            trend.add(point);
        }
        return Map.of("totals",totals,"groups",groups,"trend",trend,"itemTotals",totals);
    }

    private static final String FINDINGS="""
            SELECT s.*,f.finding_no AS "findingNo",f.finding_type AS "findingType",
                f.description,f.reply,i.content FROM selected s
            JOIN quality_finding f ON f.tenant_id=s.tenant_id AND f.version_id=s."versionId"
            JOIN quality_review_item i ON i.id=f.item_id AND i.version_id=f.version_id AND i.tenant_id=f.tenant_id WHERE true
            """;
    private String findings(Sql sql,Filter f) {
        String select=FINDINGS;
        if(filled(f.findingType)) {select+=" AND f.finding_type=?";sql.args.add(f.findingType);}
        if(filled(f.keyword)) {select+=" AND f.description ILIKE ?";sql.args.add("%"+f.keyword.trim()+"%");}
        if(f.selectedFindings!=null) {
            check(!f.selectedFindings.isEmpty() && f.selectedFindings.stream()
                    .allMatch(key->key!=null && key.matches("[0-9]+:[0-9]+")),"请重新勾选发现项");
            select+=" AND (f.version_id::text || ':' || f.finding_no::text) = ANY(string_to_array(?, ','))";
            sql.args.add(String.join(",",f.selectedFindings));
        }
        return select;
    }

    public PageResult<Map<String,Object>> details(Filter f) {
        var sql=base(f,true);
        PageResult<Map<String,Object>> result = switch(f.kind) {
            case "FINDING" -> page(sql,findings(sql,f),ORDER+",f.finding_no",f);
            case "PROJECT" -> page(sql,"SELECT \"projectId\",max(\"baseId\") AS \"baseId\",string_agg(DISTINCT \"platformName\",'、' ORDER BY \"platformName\") AS \"platformName\",count(*) AS \"reportCount\",sum(\"findingCount\") AS \"findingCount\" FROM selected GROUP BY 1"," ORDER BY 1",f);
            case "REPORT","WITH_FINDING" -> page(sql,"SELECT * FROM selected"+("REPORT".equals(f.kind)?"":" WHERE \"findingCount\">0"),ORDER,f);
            default -> throw new IllegalArgumentException("无效明细类型");
        };
        boolean read = access.can("review:query");
        boolean all = read && access.all("review");
        for (var row : result.getList()) {
            row.put("canOpen", read && (all || Objects.equals(row.get("ownerId"),access.actor())));
            for (String key : List.of("tenant_id","ownerId","draftId","editorId","lockVersion")) row.remove(key);
        }
        return result;
    }

    public List<Map<String,Object>> allFindings(Filter f) {
        var sql=base(f,true);
        return db.queryForList(sql.text+findings(sql,f)+ORDER+",f.finding_no",sql.args.toArray());
    }
    public List<Map<String,Object>> allReports(Filter f) {
        var sql=base(f,true);
        return db.queryForList(sql.text+FACTS+"SELECT * FROM facts"+ORDER,sql.args.toArray());
    }
}
