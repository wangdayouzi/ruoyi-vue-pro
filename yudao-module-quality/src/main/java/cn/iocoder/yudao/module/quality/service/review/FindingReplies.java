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

    static ReviewForm retain(ReviewForm edited, ReviewForm previous) {
        if (edited.findings().isEmpty() || previous.findings().isEmpty()) return edited;
        Map<UUID, Item> oldItems = new HashMap<>();
        for (var item : previous.items()) oldItems.put(item.itemKey(), item);
        Set<UUID> unchangedItems = new HashSet<>();
        for (var item : edited.items()) {
            if (item.equals(oldItems.get(item.itemKey()))) unchangedItems.add(item.itemKey());
        }
        Map<UUID, Finding> oldReplies = new HashMap<>();
        for (var row : previous.findings()) {
            // 尚未回复的发现项也可能已经由 QC 判定，或者已登记延期。
            oldReplies.put(row.findingKey(), row);
        }
        var rows = edited.findings().stream().map(row -> {
            var old = oldReplies.get(row.findingKey());
            if (old != null && unchangedItems.contains(row.itemKey()) && row.itemKey().equals(old.itemKey())
                    && row.findingType().equals(old.findingType()) && row.description().equals(old.description())) {
                checkTimingChange(old, previous.dueDate(), old, edited.dueDate(), ReviewForm.today());
                return old;
            }
            return row;
        }).toList();
        var last = previous.response();
        var latest = rows.stream().filter(Finding::answered)
                .max(Comparator.comparing(Finding::answeredAt)
                        .thenComparing(row -> last != null && Objects.equals(last.authorId(), row.replyAuthorId())))
                .orElse(null);
        return summarize(edited, rows, latest);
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
            boolean late = row.pastReplyDeadline(form.dueDate(), today);
            // 两个字段成对登记，已保存的计划随最终回复保留；跨日以服务端业务日期重新判定。
            if (late || row.deferred() || change.expectedDate() != null || change.overdueReason() != null) {
                expected = Objects.requireNonNullElse(change.expectedDate(), Objects.toString(expected, ""));
                reason = Objects.requireNonNullElse(change.overdueReason(), Objects.toString(reason, ""));
                check(filled(expected) && filled(reason), "延期回复须填写预计完成日期和延期原因");
                validateExpectedDate(expected, row.expectedDate(), today);
                if (!late && !expected.equals(row.expectedDate()) && filled(form.dueDate())) {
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
            var next = new Finding(row.findingKey(), row.itemKey(), row.findingType(), row.description(),
                    text, replyChanged ? Long.valueOf(actor) : row.replyAuthorId(), replyChanged ? name : row.replyAuthor(),
                    replyChanged ? time : row.answeredAt(), expected, reason,
                    replyChanged && !row.answered() ? time : row.firstReplyTime(), row.overdueMode(), row.adjustmentReason());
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

    // 保留旧数据的修复入口，禁止改判或修改截止日新产生“已回复但缺少延期信息”的记录。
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

    static String label(String mode) {
        return switch (mode) {
            case "OVERDUE" -> "逾期";
            case "ON_TIME" -> "正常";
            default -> "自动判断";
        };
    }

    static Finding adjust(Finding row, OverdueAdjustment command) {
        check(row.awaitingAction(), "已回复或已登记延期的发现项无需调整逾期判定");
        check(command.mode() != null && Set.of("AUTO", "ON_TIME", "OVERDUE").contains(command.mode()), "请选择逾期判定");
        check(!row.mode().equals(command.mode()), "逾期判定未变化");
        check(filled(command.reason()) && command.reason().strip().length() <= 300, "请填写 1 至 300 字的调整原因");
        ReviewForm.checkDocumentText(command.reason(), "调整原因");
        return new Finding(row.findingKey(), row.itemKey(), row.findingType(), row.description(),
                row.reply(), row.replyAuthorId(), row.replyAuthor(), row.answeredAt(), row.expectedDate(),
                row.overdueReason(), row.firstReplyTime(), command.mode(), command.reason().strip());
    }

    private static ReviewForm summarize(ReviewForm form, List<Finding> rows, Finding latest) {
        var assignment = form.response();
        boolean complete = !rows.isEmpty() && rows.stream().allMatch(Finding::answered);
        return form.withFindings(rows).withResponse(new Response(true, assignment.userIds(), null, complete,
                assignment.names(), latest == null ? null : latest.replyAuthorId(),
                latest == null ? null : latest.replyAuthor(), latest == null ? null : latest.answeredAt()));
    }
}
