package cn.iocoder.yudao.module.quality.controller.admin.review.vo;

import cn.iocoder.yudao.module.quality.domain.QualityReportNumber;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

public record ReviewForm(String baseId, String platformCode, Long sdUserId, Long qcUserId,
        String reviewDate, String sentDate, String dueDate, Boolean submittedOnTime, String submitReason,
        Boolean reviewedOnTime, String reviewReason, Boolean pagesMatch, String pagesReason,
        Boolean hasFinding, List<Item> items, List<Finding> findings, Response response) {
    // Report-wide assignment and completion. The author is the most recent respondent.
    public record Response(boolean required,List<Long> userIds,String text,boolean submitted,
                           String names,Long authorId,String author,String answeredAt) {}
    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    public static LocalDate today() { return LocalDate.now(BUSINESS_ZONE); }

    // 判定、人员和时间一律从锁定的报告和当前会话取得。
    public record FindingReply(UUID findingKey, String reply, String expectedDate, String overdueReason) {
        public FindingReply(UUID key, String reply) { this(key, reply, null, null); }
    }
    public record Answer(long reviewId,int lockVersion,List<FindingReply> replies) {}
    public record OverdueAdjustment(long reviewId, Integer lockVersion, UUID findingKey, String mode, String reason) {}
    public record Timing(boolean overdue, boolean automaticOverdue, boolean expectedDatePassed, boolean missingDelay) {}

    public ReviewForm withFindings(List<Finding> rows) {
        return new ReviewForm(baseId,platformCode,sdUserId,qcUserId,reviewDate,sentDate,dueDate,
                submittedOnTime,submitReason,reviewedOnTime,reviewReason,pagesMatch,pagesReason,
                hasFinding,items,rows,response);
    }

    public ReviewForm withResponse(Response value) {
        return new ReviewForm(baseId,platformCode,sdUserId,qcUserId,reviewDate,sentDate,dueDate,
                submittedOnTime,submitReason,reviewedOnTime,reviewReason,pagesMatch,pagesReason,
                hasFinding,items,findings,value);
    }

    public record Item(UUID itemKey, String itemType, String content) {}
    public record Finding(UUID findingKey, UUID itemKey, String findingType, String description,
                          String reply, Long replyAuthorId, String replyAuthor, String answeredAt,
                          String expectedDate, String overdueReason, String firstAnsweredAt,
                          String overdueMode, String adjustmentReason) {
        public Finding(UUID key, UUID item, String type, String text) {
            this(key,item,type,text,null,null,null,null);
        }
        public Finding(UUID key, UUID item, String type, String text, String reply, Long authorId, String author, String time) {
            this(key, item, type, text, reply, authorId, author, time, null, null, time, null, null);
        }
        public boolean answered() { return filled(reply) && replyAuthorId != null && filled(answeredAt); }
        public boolean deferred() { return filled(expectedDate) && filled(overdueReason); }
        public boolean awaitingAction() { return !answered() && !deferred(); }
        public String firstReplyTime() { return filled(firstAnsweredAt) ? firstAnsweredAt : answeredAt; }
        public String mode() { return Objects.requireNonNullElse(overdueMode, "AUTO"); }

        private boolean automatic(String dueDate, LocalDate asOf) {
            if (!filled(dueDate)) return false;
            String date = answered() ? firstReplyTime().substring(0, 10) : asOf.toString();
            return date.compareTo(dueDate) > 0;
        }

        // 原截止日仍用于提交校验、历史资料补录和文档归类，不代表当前仍在逾期队列。
        public boolean pastReplyDeadline(String dueDate, LocalDate asOf) {
            return switch (mode()) {
                case "ON_TIME" -> false;
                case "OVERDUE" -> true;
                default -> automatic(dueDate, asOf);
            };
        }

        public boolean overdue(String dueDate, LocalDate asOf) {
            return awaitingAction() && pastReplyDeadline(dueDate, asOf);
        }

        public boolean missingDelay(String dueDate, LocalDate asOf) {
            return answered() && !deferred() && pastReplyDeadline(dueDate, asOf);
        }

        public Timing timing(String dueDate, LocalDate asOf) {
            return new Timing(overdue(dueDate, asOf), awaitingAction() && automatic(dueDate, asOf),
                    deferred() && !answered() && expectedDate.compareTo(asOf.toString()) < 0,
                    missingDelay(dueDate, asOf));
        }
    }
    public ReviewForm {
        baseId = QualityReportNumber.normalize(baseId);
    }

    public record Snapshot(ReviewForm form, String platformName, String sdName, String qcName) {
        public String baseId() { return form.baseId(); }
        public Snapshot withForm(ReviewForm updated) {
            return new Snapshot(updated,platformName,sdName,qcName);
        }
    }
    public record Command(UUID requestId, Long reviewId, Long draftId, Integer lockVersion, Long versionId,
                          String reason, ReviewForm form) {}
    public record Result(Long reviewId, Long draftId, int lockVersion, Long versionId, Integer versionNo, String reportNo) {}

    public static void check(boolean ok, String message) {
        if (!ok) throw invalidParamException(message);
    }
    public static boolean filled(String text) {
        return text != null && text.codePoints().anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c));
    }

    // Reject characters that cannot be represented in the XML parts of the Word/Excel files.
    private static final Pattern INVALID_XML = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x{FFFE}\\x{FFFF}]");
    private static void checkXmlText(String value, String field) {
        check(value == null || !INVALID_XML.matcher(value).find(), field + "含有无效控制字符，请清理后再保存");
    }

    public static void checkDocumentText(String value, String field) {
        if (value == null) return;
        checkXmlText(value, field);
        check(value.length() <= 32767, field + "超过 Excel 单元格长度上限");
    }

    private static LocalDate parseDate(String text) {
        try {
            LocalDate date = LocalDate.parse(text);
            check(date.getYear() >= 1 && date.getYear() <= 9999, "日期格式应为 yyyy-MM-dd");
            return date;
        } catch (DateTimeParseException e) {
            throw invalidParamException("日期格式应为 yyyy-MM-dd");
        }
    }

    public void validate() {
        validate(false);
    }

    public void validate(boolean allowEmptyDeadlineWithoutFindings) {
        check(items != null && findings != null, "缺少审核内容或发现项列表");
        Map<UUID,String> categories = new HashMap<>();
        boolean folder = false;
        for (var row : items) {
            check(row != null && row.itemKey != null && !categories.containsKey(row.itemKey), "审核内容标识重复或为空");
            String type = Objects.toString(row.itemType, "");
            check(Set.of("DTS","REPORT","FOLDER","OTHER").contains(type), "审核类别错误");
            categories.put(row.itemKey, type.equals("FOLDER") ? "OTHER" : type);
            folder |= type.equals("FOLDER");
            checkDocumentText(row.content, "审核内容");
            check(filled(row.content), "请填写审核内容");
        }
        Set<UUID> seen = new HashSet<>();
        for (var row : findings) {
            check(row != null && row.findingKey != null && seen.add(row.findingKey), "发现项标识重复或为空");
            checkDocumentText(row.description, "发现描述");
            check(!filled(row.reply) && row.replyAuthorId == null && row.replyAuthor == null && row.answeredAt == null
                            && row.firstAnsweredAt == null && row.expectedDate == null && row.overdueReason == null
                            && row.overdueMode == null && row.adjustmentReason == null,
                    "审核表单不能修改回复、延期信息或逾期判定");
            if (row.itemKey != null) check(categories.containsKey(row.itemKey)
                    && categories.get(row.itemKey).equals(row.findingType), "发现分类与审核内容不一致");
            check(row.itemKey != null && filled(row.description), "请选择关联审核内容并填写发现描述");
        }
        if (!findings.isEmpty()) {
            check(response!=null && response.required() && response.userIds()!=null && !response.userIds().isEmpty(),
                    "有发现项的报告必须指定回复人");
            check(!filled(response.text()), "请由指定人员在发现项回复页面提交回复");
        } else {
            check(response==null || !response.required() && !filled(response.text()),"无发现项的报告无需回复");
        }
        QualityReportNumber.projectNumber(baseId);
        check(filled(platformCode) && sdUserId != null && qcUserId != null, "请选择平台、SD 和 QC");
        check(!items.isEmpty(), "请至少添加一条审核内容");
        check(hasFinding != null && hasFinding == !findings.isEmpty(), "发现项选择与实际条数不一致");
        check(filled(reviewDate) && filled(sentDate), "请补全日期");
        check(filled(dueDate) || (allowEmptyDeadlineWithoutFindings && !hasFinding), "请选择回复截止日期");
        LocalDate sent = parseDate(sentDate);
        check(!sent.isBefore(parseDate(reviewDate)), "发送日期不得早于审核日期");
        if (filled(dueDate)) check(!parseDate(dueDate).isBefore(sent), "回复截止日期不能早于发送日期");
        question(folder, submittedOnTime, submitReason, "研究记录是否按时提交");
        question(folder, reviewedOnTime, reviewReason, "15 个工作日内审核");
        question(folder, pagesMatch, pagesReason, "页数匹配");
    }

    private static void question(boolean required, Boolean answer, String reason, String label) {
        checkXmlText(reason, label + "理由");
        check(!required || answer != null, "请核对记录本选项：" + label);
        check(Boolean.FALSE.equals(answer) == filled(reason), "请核对否的理由：" + label);
    }
}
