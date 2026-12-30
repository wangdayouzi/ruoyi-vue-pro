package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.filled;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** Only the locked report version can supply an existing reply or signature. */
final class FindingReplies {
    private FindingReplies() {}

    record Revision(ReviewForm form, boolean needsNotice) {}

    static Revision retain(ReviewForm edited, ReviewForm previous) {
        if (edited.findings().isEmpty() || previous.findings().isEmpty()) {
            return new Revision(edited, !Objects.equals(edited.hasFinding(), previous.hasFinding()));
        }
        Map<UUID, Item> oldItems = new HashMap<>();
        for (var item : previous.items()) oldItems.put(item.itemKey(), item);
        Set<UUID> unchangedItems = new HashSet<>();
        for (var item : edited.items()) {
            if (item.equals(oldItems.get(item.itemKey()))) unchangedItems.add(item.itemKey());
        }
        Map<UUID, Finding> oldReplies = new HashMap<>();
        for (var row : previous.findings()) {
            // 尚未回复的发现项也可能已有正常回复许可或延期计划。
            oldReplies.put(row.findingKey(), row);
        }
        // 复用回复的条件也是通知的边界。新增或实质修改一条或多条，整个版本只提醒一次。
        boolean needsNotice = false;
        List<Finding> rows = new ArrayList<>(edited.findings().size());
        for (var row : edited.findings()) {
            var old = oldReplies.get(row.findingKey());
            if (old != null && unchangedItems.contains(row.itemKey()) && row.itemKey().equals(old.itemKey())
                    && row.findingType().equals(old.findingType()) && row.description().equals(old.description())) {
                checkTimingChange(old, previous.dueDate(), old, edited.dueDate(), ReviewForm.today());
                rows.add(old);
            } else {
                rows.add(row);
                needsNotice = true;
            }
        }
        var last = previous.response();
        var latest = rows.stream().filter(Finding::answered)
                .max(Comparator.comparing(Finding::answeredAt)
                        .thenComparing(row -> last != null && Objects.equals(last.authorId(), row.replyAuthorId())))
                .orElse(null);
        return new Revision(summarize(edited, rows, latest), needsNotice);
    }

    static ReviewForm apply(ReviewForm form, List<FindingReply> changes, long actor, String name, String time) {
        check(changes != null && !changes.isEmpty(), "请至少提交一条回复或延期信息");
        Map<UUID, FindingReply> patch = new HashMap<>();
        for (var change : changes) {
            check(change != null && change.findingKey() != null, "缺少发现项标识");
            ReviewForm.checkDocumentText(change.reply(), "回复");
            ReviewForm.checkDocumentText(change.overdueReason(), "延期原因");
            check(patch.put(change.findingKey(), change) == null, "发现项标识重复");
        }
        LocalDate today = LocalDate.parse(time.substring(0, 10));
        List<Finding> rows = new ArrayList<>();
        Finding latest = null;
        for (var row : form.findings()) {
            FindingReply change = patch.remove(row.findingKey());
            if (change == null) {
                rows.add(row);
                continue;
            }
            String text = filled(change.reply()) ? change.reply() : null;
            check(text != null || !row.answered(), "已提交的回复不能清空");
            String expected = row.expectedDate();
            String reason = row.overdueReason();
            boolean delayRequired = row.deferred() || row.deadlineRequiresDelay(form.dueDate(), today);
            // 两个字段成对登记，已保存的计划随最终回复保留；跨日以服务端业务日期重新判定。
            if (delayRequired || change.expectedDate() != null || change.overdueReason() != null) {
                expected = Objects.requireNonNullElse(change.expectedDate(), Objects.toString(expected, ""));
                reason = Objects.requireNonNullElse(change.overdueReason(), Objects.toString(reason, ""));
                check(filled(expected) && filled(reason), "延期回复须填写预计完成日期和延期原因");
                validateExpectedDate(expected, row.expectedDate(), today);
                if (!expected.equals(row.expectedDate()) && filled(form.dueDate())) {
                    check(expected.compareTo(form.dueDate()) > 0, "提前登记的预计完成日期须晚于回复截止日期");
                }
            } else {
                check(text != null, "请填写发现项回复");
            }
            boolean replyChanged = text != null && !Objects.equals(text, row.reply());
            if (!replyChanged && Objects.equals(expected, row.expectedDate()) && Objects.equals(reason, row.overdueReason())) {
                rows.add(row);
                continue;
            }
            // 只登记延期不产生回复人或回复时间。补充延期信息也不覆盖原回复的署名。
            // 重新选择延期后按新计划处理，之前的许可原因保留在历史版本。
            boolean registeringDelay = !row.deferred() && filled(expected) && filled(reason);
            var next = new Finding(row.findingKey(), row.itemKey(), row.findingType(), row.description(),
                    text, replyChanged ? Long.valueOf(actor) : row.replyAuthorId(), replyChanged ? name : row.replyAuthor(),
                    replyChanged ? time : row.answeredAt(), expected, reason,
                    replyChanged && !row.answered() ? time : row.firstReplyTime(),
                    registeringDelay ? null : row.overdueMode(), registeringDelay ? null : row.adjustmentReason());
            rows.add(next);
            if (replyChanged) latest = next;
        }
        check(patch.isEmpty(), "发现项已变化，请重新打开报告");
        check(!rows.equals(form.findings()), "回复或延期信息没有变化");
        return latest == null ? form.withFindings(rows) : summarize(form, rows, latest);
    }

    private static void validateExpectedDate(String value, String previous, LocalDate today) {
        try {
            LocalDate date = LocalDate.parse(value);
            check(date.getYear() >= 1 && date.getYear() <= 9999 && date.toString().equals(value), "预计完成日期格式错误");
            check(value.equals(previous) || !date.isBefore(today), "新填的预计完成日期不能早于今天");
        } catch (DateTimeParseException ex) {
            throw invalidParamException("预计完成日期格式应为 yyyy-MM-dd");
        }
    }

    // 保留旧数据的修复入口，禁止修改截止日新产生“已回复但缺少延期信息”的记录。
    static void checkTimingChange(Finding before, String previousDue, Finding after, String due, LocalDate today) {
        if (after.missingDelay(due, today) && !before.missingDelay(previousDue, today)) {
            throw invalidParamException("新的截止日期早于首次回复日期，请先由指定回复人登记预计完成日期和延期原因");
        }
    }

    static String describe(ReviewForm before, ReviewForm after) {
        for (int i = 0; i < before.findings().size(); i++) {
            if (!Objects.equals(before.findings().get(i).reply(), after.findings().get(i).reply())) {
                return before.response().submitted() ? "修改发现项回复" : "提交发现项回复";
            }
        }
        return "登记或更新延期信息";
    }

    static Finding allowNormalReply(Finding row, String dueDate, LocalDate today, String reason) {
        check(!row.answered(), "已回复的发现项不能更改回复方式");
        check(row.deferred() || row.overdue(dueDate, today), "仅逾期未回复或已登记延期且未回复的发现项可使用「允许改为正常回复」");
        check(filled(reason) && reason.strip().length() <= 300, "请填写 1 至 300 字的操作原因");
        ReviewForm.checkDocumentText(reason, "操作原因");
        // 当前版本解除延期要求，原版本保留预计完成日期和原因。项目组仍须自行选择并提交回复。
        return new Finding(row.findingKey(), row.itemKey(), row.findingType(), row.description(),
                row.reply(), row.replyAuthorId(), row.replyAuthor(), row.answeredAt(), null, null,
                row.firstReplyTime(), "ON_TIME", reason.strip());
    }

    private static ReviewForm summarize(ReviewForm form, List<Finding> rows, Finding latest) {
        var assignment = form.response();
        boolean complete = !rows.isEmpty() && rows.stream().allMatch(Finding::answered);
        return form.withFindings(rows).withResponse(new Response(true, assignment.userIds(), null, complete,
                assignment.names(), latest == null ? null : latest.replyAuthorId(),
                latest == null ? null : latest.replyAuthor(), latest == null ? null : latest.answeredAt()));
    }
}
