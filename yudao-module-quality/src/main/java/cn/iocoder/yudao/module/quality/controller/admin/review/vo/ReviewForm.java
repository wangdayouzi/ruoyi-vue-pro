package cn.iocoder.yudao.module.quality.controller.admin.review.vo;

import java.util.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

public record ReviewForm(Long projectId, String platformCode, Long sdUserId, Long qcUserId,
        String reviewDate, String sentDate, String dueDate, Boolean submittedOnTime, String submitReason,
        Boolean reviewedOnTime, String reviewReason, Boolean pagesMatch, String pagesReason,
        Boolean hasFinding, List<Item> items, List<Finding> findings, Response response) {
    // Null on historical versions with individual finding replies.
    public record Response(boolean required,List<Long> userIds,String text,boolean submitted,
                           String names,Long authorId,String author,String answeredAt) {}
    public record FindingReply(UUID findingKey, String reply) {}
    public record Answer(long reviewId,int lockVersion,List<FindingReply> replies) {}

    public ReviewForm withFindings(List<Finding> rows) {
        return new ReviewForm(projectId,platformCode,sdUserId,qcUserId,reviewDate,sentDate,dueDate,
                submittedOnTime,submitReason,reviewedOnTime,reviewReason,pagesMatch,pagesReason,
                hasFinding,items,rows,response);
    }

    // Order and blank rows are not part of the signed reply content.
    public Map<UUID,String> repliesByKey() {
        Map<UUID,String> result=new HashMap<>();
        for(var row:findings) if(filled(row.reply())) result.put(row.findingKey(),row.reply());
        return result;
    }

    // A signature covers the findings and their replies, independent of their display order.
    public boolean sameReplyContent(ReviewForm other) {
        return findings.size() == other.findings.size()
                && new HashSet<>(findings).equals(new HashSet<>(other.findings));
    }

    public ReviewForm withResponse(Response value) {
        return new ReviewForm(projectId,platformCode,sdUserId,qcUserId,reviewDate,sentDate,dueDate,
                submittedOnTime,submitReason,reviewedOnTime,reviewReason,pagesMatch,pagesReason,
                hasFinding,items,findings,value);
    }

    public record Item(UUID itemKey, String itemType, String content) {}
    public record Finding(UUID findingKey, UUID itemKey, String findingType, String description, String reply) {
        public Finding {
            if (reply != null && reply.isBlank()) reply = null;
        }
        public Finding(UUID key, UUID item, String type, String text) { this(key,item,type,text,null); }
    }
    public record Snapshot(ReviewForm form, String baseId, Integer cityId, String platformName,
                           String sdName, String qcName) {}
    public record Command(UUID requestId, Long reviewId, Long draftId, Integer lockVersion, Long versionId,
                          String reason, ReviewForm form) {}
    public record Result(Long reviewId, Long draftId, int lockVersion, Long versionId, Integer versionNo, String reportNo) {}

    public static void check(boolean ok, String message) {
        if (!ok) throw invalidParamException(message);
    }
    public static boolean filled(String text) { return text != null && !text.isBlank(); }

    public void validate() {
        check(items != null && findings != null, "缺少审核内容或发现项列表");
        Map<UUID,String> categories = new HashMap<>();
        boolean folder = false;
        for (var row : items) {
            check(row != null && row.itemKey != null && !categories.containsKey(row.itemKey), "审核内容标识重复或为空");
            String type = Objects.toString(row.itemType, "");
            check(Set.of("DTS","REPORT","FOLDER","OTHER").contains(type), "审核类别错误");
            categories.put(row.itemKey, type.equals("FOLDER") ? "OTHER" : type);
            folder |= type.equals("FOLDER");
            check(row.content==null || row.content.length()<=32767,"审核内容超过 Excel 单元格长度上限");
            check(filled(row.content), "请填写审核内容");
        }
        Set<UUID> seen = new HashSet<>();
        for (var row : findings) {
            check(row != null && row.findingKey != null && seen.add(row.findingKey), "发现项标识重复或为空");
            check(row.description==null || row.description.length()<=32767,"发现描述超过 Excel 单元格长度上限");
            check(row.reply==null || row.reply.length()<=32767,"回复超过 Excel 单元格长度上限");
            if (row.itemKey != null) check(categories.containsKey(row.itemKey)
                    && categories.get(row.itemKey).equals(row.findingType), "发现分类与审核内容不一致");
            check(row.itemKey != null && filled(row.description), "请选择关联审核内容并填写发现描述");
        }
        check(!Boolean.TRUE.equals(hasFinding) || response!=null, "请选择指定人员回复或无需回复");
        if (response!=null) {
            check(!filled(response.text()), "请按发现项逐条填写回复");
            check(!response.required() || Boolean.TRUE.equals(hasFinding),"无发现项的报告无需回复");
            if (response.required()) {
                check(response.userIds()!=null && !response.userIds().isEmpty(),"请指定回复人");
            }
        }
        check(projectId != null && filled(platformCode) && sdUserId != null && qcUserId != null, "请选择项目、平台、SD 和 QC");
        check(!items.isEmpty(), "请至少添加一条审核内容");
        check(hasFinding != null && hasFinding == !findings.isEmpty(), "发现项选择与实际条数不一致");
        check(filled(reviewDate) && filled(sentDate), "请补全日期");
        check(filled(dueDate), "请选择回复截止日期");
        check(sentDate.compareTo(reviewDate) >= 0, "发送日期不得早于审核日期");
        check(dueDate.compareTo(sentDate) >= 0, "回复截止日期不能早于发送日期");
        question(folder, submittedOnTime, submitReason, "7 个工作日内提交");
        question(folder, reviewedOnTime, reviewReason, "15 个工作日内审核");
        question(folder, pagesMatch, pagesReason, "页数匹配");
    }

    private static void question(boolean required, Boolean answer, String reason, String label) {
        check(!required || answer != null, "请核对记录本选项：" + label);
        check(Boolean.FALSE.equals(answer) == filled(reason), "请核对否的理由：" + label);
    }
}
