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
        assertFalse(planned.timing(form.dueDate(), due.plusDays(1)).automaticOverdue());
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
    void onlyUnansweredFindingsWithoutAPlanCanBeOverdue() {
        var asOf = due.plusDays(1);
        assertFalse(finding.overdue(form.dueDate(), due));
        assertTrue(finding.overdue(form.dueDate(), asOf));
        var force = new OverdueAdjustment(1, 1, key, "OVERDUE", "例外");
        var forced = FindingReplies.adjust(finding, force);
        assertTrue(forced.overdue(form.dueDate(), due));
        var waiting = FindingReplies.apply(form.withFindings(List.of(forced)),
                List.of(new FindingReply(key, null, "2027-01-02", "等待复核")), 3L, "甲", "2027-01-01 12:00:00");
        var planned = waiting.findings().get(0);
        assertFalse(planned.overdue(form.dueDate(), asOf));
        assertFalse(planned.overdue(form.dueDate(), due.plusDays(5)));
        assertTrue(planned.timing(form.dueDate(), due.plusDays(5)).expectedDatePassed());
        var reset = new OverdueAdjustment(1, 1, key, "AUTO", "改回自动");
        assertThrows(ServiceException.class, () -> FindingReplies.adjust(planned, reset));
        var legacy = findingWithReply("2027-01-01 12:00:00");
        var timing = legacy.timing(form.dueDate(), asOf);
        assertTrue(timing.missingDelay());
        assertFalse(timing.overdue());
        assertFalse(timing.automaticOverdue());
        assertThrows(ServiceException.class, () -> FindingReplies.adjust(legacy, force));
    }

    @Test
    void ordinaryEditCannotInjectOrEraseAnOverride() {
        var adjusted = FindingReplies.adjust(finding, new OverdueAdjustment(1, 1, key, "OVERDUE", "例外"));
        var snapshot = form.withFindings(List.of(adjusted));
        assertThrows(ServiceException.class, snapshot::validate);
        assertEquals(adjusted, FindingReplies.retain(form, snapshot).findings().get(0));
        var replacement = new Finding(key, item.itemKey(), "DTS", "缺少记录");
        assertEquals(replacement, FindingReplies.retain(form.withFindings(List.of(replacement)), snapshot).findings().get(0));
    }
}
