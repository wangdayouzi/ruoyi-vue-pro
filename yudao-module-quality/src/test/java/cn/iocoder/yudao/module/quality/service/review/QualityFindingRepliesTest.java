package cn.iocoder.yudao.module.quality.service.review;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class QualityFindingRepliesTest {
    private final UUID key = UUID.randomUUID();
    private final Item item = new Item(UUID.randomUUID(), "DTS", "记录表");
    private final Finding finding = new Finding(key, item.itemKey(), "DTS", "日期不一致");
    private final LocalDate due = LocalDate.of(2026, 12, 31);
    private final ReviewForm form = new ReviewForm("NB001", "IMMUNE", 1L, 2L, "2026-12-24", "2026-12-24",
            due.toString(), null, null, null, null, null, null, true, List.of(item), List.of(finding),
            new Response(true, List.of(3L, 4L), null, false, null, null, null, null));

    @Test
    void registerEarlyAndReplyOnTimeOrAfterDeadline() {
        String now = "2026-12-28 10:00:00";
        for (var bad : List.of(new FindingReply(key, "已完成", "2027-01-02", " "),
                new FindingReply(key, "", null, "待核对"), new FindingReply(key, null, form.dueDate(), "待核对"))) {
            assertThrows(ServiceException.class, () -> FindingReplies.apply(form, List.of(bad), 3, "甲", now));
        }
        var plan = new FindingReply(key, null, "2027-01-02", "待核对");
        var waiting = FindingReplies.apply(form, List.of(plan), 3, "甲", now);
        var planned = waiting.findings().get(0);
        assertTrue(planned.deferred());
        assertFalse(planned.answered());
        assertNull(planned.firstReplyTime());
        assertFalse(waiting.response().submitted());
        assertFalse(planned.overdue(form.dueDate(), due));
        assertFalse(planned.overdue(form.dueDate(), due.plusDays(1)));
        assertFalse(planned.timing(form.dueDate(), due.plusDays(1)).normalReplyAllowed());
        var onTime = FindingReplies.apply(waiting, List.of(new FindingReply(key, "已核对")), 4, "乙", now);
        var replied = onTime.findings().get(0);
        assertTrue(replied.deferred());
        assertTrue(onTime.response().submitted());
        assertFalse(replied.overdue(form.dueDate(), due.plusDays(3)));
        assertThrows(ServiceException.class, () -> FindingReplies.checkTimingChange(replied, form.dueDate(),
                findingWithReply(now), "2026-12-27", due));
        var late = FindingReplies.apply(waiting, List.of(new FindingReply(key, "已核对")), 4, "乙", "2027-01-01 00:00:01");
        assertFalse(late.findings().get(0).overdue(form.dueDate(), due.plusDays(2)));
    }

    private Finding findingWithReply(String time) {
        return new Finding(key, item.itemKey(), "DTS", "日期不一致", "已核对", 4L, "乙", time);
    }

    @Test
    void correctionAfterTheDeadlineKeepsTheFirstResponseDate() {
        String first = "2026-12-31 23:59:59";
        var sent = FindingReplies.apply(form, List.of(new FindingReply(key, "已核对")), 3L, "甲", first);
        var fixed = FindingReplies.apply(sent, List.of(new FindingReply(key, "已核对日期")), 4L, "乙", "2027-01-01 00:00:02");
        var row = fixed.findings().get(0);
        assertEquals(first, row.firstReplyTime());
        assertEquals(4L, row.replyAuthorId());
        assertFalse(row.overdue(form.dueDate(), due.plusDays(3)));
    }

    @Test
    void missedEstimateCanStillBeAnsweredWithoutMovingTheDeadline() {
        var delay = new FindingReply(key, null, "2027-01-02", "核对中");
        var waiting = FindingReplies.apply(form, List.of(delay), 3L, "甲", "2027-01-01 00:00:00");
        assertTrue(waiting.findings().get(0).timing(form.dueDate(), due.plusDays(3)).expectedDatePassed());
        var sent = FindingReplies.apply(waiting, List.of(new FindingReply(key, "已更正")), 4L, "乙", "2027-01-03 12:00:00");
        var row = sent.findings().get(0);
        assertEquals("2027-01-02", row.expectedDate());
        assertEquals(form.dueDate(), sent.dueDate());
        assertFalse(row.overdue(form.dueDate(), due.plusDays(4)));
        assertFalse(row.timing(form.dueDate(), due.plusDays(4)).expectedDatePassed());
    }

    @Test
    void deadlineBlocksDirectReplyUntilQcAllowsIt() {
        var asOf = due.plusDays(1);
        String time = "2027-01-01 00:00:00";
        var answer = List.of(new FindingReply(key, "已处理"));
        assertFalse(finding.overdue(form.dueDate(), due));
        assertThrows(ServiceException.class, () -> FindingReplies.allowNormalReply(finding, form.dueDate(), due, "提前放开"));
        assertTrue(finding.overdue(form.dueDate(), asOf));
        assertThrows(ServiceException.class, () -> FindingReplies.apply(form, answer, 3, "甲", time));
        for (var reason : List.of(" ", "字".repeat(301))) {
            assertThrows(ServiceException.class, () -> FindingReplies.allowNormalReply(finding, form.dueDate(), asOf, reason));
        }
        var allowed = FindingReplies.allowNormalReply(finding, form.dueDate(), asOf, " 特殊情况 ");
        assertEquals("特殊情况", allowed.adjustmentReason());
        assertTrue(allowed.timing(form.dueDate(), asOf).normalReplyAllowed());
        assertFalse(allowed.overdue(form.dueDate(), asOf));
        assertThrows(ServiceException.class, () -> FindingReplies.allowNormalReply(allowed, form.dueDate(), asOf, "重复"));
        var waived = form.withFindings(List.of(allowed));
        var done = FindingReplies.apply(waived, answer, 3, "甲", time).findings().get(0);
        assertTrue(done.answered());
        assertFalse(done.deferred());
        assertFalse(done.timing(form.dueDate(), asOf).missingDelay());
        assertThrows(ServiceException.class, () -> FindingReplies.allowNormalReply(done, form.dueDate(), asOf, "已回复"));
        var deferred = FindingReplies.apply(waived, List.of(new FindingReply(key, null, "2027-01-02", "等待复核")),
                3, "甲", time).findings().get(0);
        assertTrue(deferred.deferred());
        assertFalse(deferred.normalReplyAllowed());
        assertNull(deferred.adjustmentReason());
        var legacy = findingWithReply(time).timing(form.dueDate(), asOf);
        assertTrue(legacy.missingDelay());
        assertFalse(legacy.overdue());
    }

    @Test
    void qcCanReleaseARegisteredDelayBeforeOrAfterTheDeadline() {
        var plan = new FindingReply(key, null, "2027-01-02", "等待复核");
        var waiting = FindingReplies.apply(form, List.of(plan), 3, "甲", "2026-12-29 12:00:00");
        var planned = waiting.findings().get(0);
        assertThrows(ServiceException.class, () -> FindingReplies.apply(waiting,
                List.of(new FindingReply(key, "已完成", "", "")), 4, "乙", "2026-12-30 12:00:00"));
        for (var date : List.of(due.minusDays(1), due.plusDays(5))) {
            var allowed = FindingReplies.allowNormalReply(planned, form.dueDate(), date, "已核实");
            assertNull(allowed.expectedDate());
            assertNull(allowed.overdueReason());
            assertFalse(allowed.answered());
            assertFalse(allowed.timing(form.dueDate(), date).expectedDatePassed());
            assertTrue(planned.deferred());
        }
    }

    @Test
    void ordinaryEditCannotInjectOrEraseAnOverride() {
        var adjusted = FindingReplies.allowNormalReply(finding, form.dueDate(), due.plusDays(1), "例外");
        var snapshot = form.withFindings(List.of(adjusted));
        assertThrows(ServiceException.class, snapshot::validate);
        var unchanged = FindingReplies.retain(form, snapshot);
        assertFalse(unchanged.needsNotice());
        assertEquals(adjusted, unchanged.form().findings().get(0));
        var replacement = new Finding(key, item.itemKey(), "DTS", "缺少记录");
        var changed = FindingReplies.retain(form.withFindings(List.of(replacement)), snapshot);
        assertTrue(changed.needsNotice());
        assertEquals(replacement, changed.form().findings().get(0));
    }

    @Test
    void changingReviewedContentReopensAffectedFindingsButMovingDeadlineKeepsThePlan() {
        var second = new Finding(UUID.randomUUID(), item.itemKey(), "DTS", "需补充原始记录");
        var submitted = form.withFindings(List.of(finding, second));
        var previous = FindingReplies.apply(submitted, List.of(new FindingReply(key, "已核对"),
                new FindingReply(second.findingKey(), null, "2027-01-02", "待复核")), 3, "甲", "2026-12-30 12:00:00");
        var revised = new ReviewForm(form.baseId(), form.platformCode(), 1L, 2L, form.reviewDate(), form.sentDate(),
                "2027-01-05", null, null, null, null, null, null, true, form.items(),
                submitted.findings(), form.response());
        var datesOnly = FindingReplies.retain(revised, previous);
        assertFalse(datesOnly.needsNotice());
        assertEquals(previous.findings(), datesOnly.form().findings());

        var newItem = new Item(item.itemKey(), "DTS", "更正后的核对表");
        var edited = new ReviewForm(form.baseId(), form.platformCode(), 1L, 2L, form.reviewDate(), form.sentDate(),
                form.dueDate(), null, null, null, null, null, null, true, List.of(newItem),
                submitted.findings(), form.response());
        var change = FindingReplies.retain(edited, previous);
        assertTrue(change.needsNotice());
        assertEquals(submitted.findings(), change.form().findings());
    }
}
