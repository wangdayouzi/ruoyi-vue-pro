package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Finding;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Item;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Snapshot;
import cn.iocoder.yudao.module.quality.service.review.ReviewDiff;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class QualityReviewDiffTest {
    private Snapshot snapshot(List<Item> items, List<Finding> findings) {
        var form = new ReviewForm("NB001", "IMMUNE", 2L, 3L, "2026-12-01", "2026-12-02", "2026-12-09",
                null, null, null, null, null, null, true, items, findings,
                new ReviewForm.Response(true, List.of(4L), null, false, "甲", null, null, null));
        return new Snapshot(form, "免疫", "乙", "丙");
    }

    @Test
    void reassignmentDistinguishesIdenticalNamesWithoutChangingRawComparison() {
        var before = assigned(List.of(4L), "王明");
        var after = assigned(List.of(5L), "王明");
        var change = assignmentChange(before, after);
        assertEquals("王明 (#4)", change.before());
        assertEquals("王明 (#5)", change.after());
        var raw = ReviewDiff.compare(before.form(), after.form());
        assertEquals(1, raw.size());
        assertEquals(List.of(4L), raw.get(0).before());
        assertEquals(List.of(5L), raw.get(0).after());
        assertTrue(ReviewDiff.display(before, assigned(List.of(4L), "改名")).isEmpty());
    }

    @Test
    void eachVersionUsesItsOwnOrderedNamesAndIdsIncludingInitialAssignment() {
        var before = assigned(List.of(8L, 4L), "王明、王明");
        var after = assigned(List.of(4L, 9L), "王明、赵兰");
        var change = assignmentChange(before, after);
        assertEquals("王明 (#8)、王明 (#4)", change.before());
        assertEquals("王明 (#4)、赵兰 (#9)", change.after());
        var first = (Map<?, ?>) ReviewDiff.display(null, before).get(0).after();
        assertEquals(change.before(), first.get("指定回复人"));
    }

    @Test
    void missingOrAmbiguousSnapshotsDoNotMislabelPeople() {
        var current = assigned(List.of(4L), "王明");
        var empty = current.withForm(current.form().withResponse(null));
        assertNull(assignmentChange(current, empty).after());
        assertNull(assignmentChange(assigned(List.of(), null), current).before());
        assertEquals("原姓名", assignmentChange(assigned(null, "原姓名"), current).before());
        assertEquals("#7、#8", assignmentChange(current, assigned(List.of(7L, 8L), null)).after());
        assertEquals("王、明、赵兰\n人员 ID #7、#8",
                assignmentChange(current, assigned(List.of(7L, 8L), "王、明、赵兰")).after());
        assertEquals("原姓名\n人员 ID #7",
                assignmentChange(current, assigned(Arrays.asList(null, 7L), "原姓名")).after());
    }

    private Snapshot assigned(List<Long> userIds, String names) {
        var source = snapshot(List.of(), List.of());
        var response = new ReviewForm.Response(true, userIds, null, false, names, null, null, null);
        return source.withForm(source.form().withResponse(response));
    }

    private static ReviewDiff.Change assignmentChange(Snapshot before, Snapshot after) {
        return ReviewDiff.display(before, after).stream()
                .filter(change -> change.field().equals("指定回复人")).findFirst().orElseThrow();
    }

    @Test
    void movedFindingKeepsItsIdentityAndPositionsOnEveryChange() {
        var item = new Item(UUID.randomUUID(), "REPORT", "OTHER");
        var first = new Finding(UUID.randomUUID(), item.itemKey(), "REPORT", "REPORT");
        var second = new Finding(UUID.randomUUID(), item.itemKey(), "REPORT", "REPORT");
        var replied = new Finding(second.findingKey(), item.itemKey(), "REPORT", "REPORT",
                "OTHER", 4L, "甲", "2026-12-03 09:10:00");
        var changes = ReviewDiff.display(snapshot(List.of(item), List.of(first, second)),
                snapshot(List.of(item), List.of(replied, first)));
        assertEquals(2, changes.stream().filter(c -> c.action().equals("排序")).count());
        assertTrue(changes.stream().noneMatch(c -> c.action().equals("新增") || c.action().equals("删除")));
        var reply = changes.stream().filter(c -> c.field().equals("回复")).findFirst().orElseThrow();
        assertEquals(second.findingKey().toString(), reply.rowKey());
        assertEquals(2, reply.beforeNo());
        assertEquals(1, reply.afterNo());
        assertEquals("OTHER", reply.after());
    }

    @Test
    void additionsAndRemovalsOnlyShowTheirOwnVersionPosition() {
        var item = new Item(UUID.randomUUID(), "REPORT", "OTHER");
        var replacement = new Item(UUID.randomUUID(), "DTS", "REPORT");
        var a = snapshot(List.of(item), List.of(new Finding(UUID.randomUUID(), item.itemKey(), "REPORT", "a")));
        var b = snapshot(List.of(replacement), List.of(new Finding(UUID.randomUUID(), replacement.itemKey(), "DTS", "b")));
        var changes = ReviewDiff.display(a, b);
        assertEquals(4, changes.size());
        for (var change : changes) {
            if (change.action().equals("新增")) {
                assertNull(change.beforeNo());
                assertEquals(1, change.afterNo());
            } else {
                assertEquals("删除", change.action());
                assertEquals(1, change.beforeNo());
                assertNull(change.afterNo());
            }
        }
        var basic = ReviewDiff.display(null, a).get(0);
        assertEquals("报告", basic.section());
        assertNull(basic.beforeNo());
        assertNull(basic.afterNo());
    }
}
