package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectNumberMapper.Project;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper.NumberedReview;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService.Command;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService.Request;
import cn.iocoder.yudao.module.quality.service.review.QualityProjectNumberService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityNumberCorrectionTest {
    private static final Project PROJECT = new Project(124L, "NB01");
    private final QualityAccess access = mock(QualityAccess.class);
    private final QualityProjectNumberMapper counters = mock(QualityProjectNumberMapper.class);
    private final QualityReviewMapper reviews = mock(QualityReviewMapper.class);
    private final QualityFileMapper files = mock(QualityFileMapper.class);
    private final QualityOpeningService service = new QualityOpeningService(
            access, new QualityProjectNumberService(counters, access), reviews, files);

    @BeforeEach
    void admin() {
        when(access.all("review")).thenReturn(true);
        when(access.tenant()).thenReturn(124L);
        when(access.actor()).thenReturn(12L);
        when(counters.isEnabled(124L)).thenReturn(true);
    }

    @Test
    void firstOpeningCanBeCorrectedFromNineToEightUntilAReportIsIssued() {
        when(counters.lockCounter(PROJECT)).thenReturn(9);
        when(counters.updateLastNo(PROJECT, 9, 8)).thenReturn(1);
        assertThrows(ServiceException.class, () -> service.save(new Command("NB01", BigDecimal.valueOf(8), 7)));
        var saved = service.save(new Command("NB01", BigDecimal.valueOf(8), 9));
        assertEquals("NB01-QC-P009", saved.nextNo());
        verify(counters).updateLastNo(PROJECT, 9, 8);
        verify(access).log(eq("设置期初编号"), eq("NB01"), isNull(), isNull(), contains("由 9 调整为 8"));
        when(counters.selectLatestReportNo(PROJECT)).thenReturn("NB01-QC-P009");
        assertThrows(ServiceException.class, () -> service.save(new Command("NB01", BigDecimal.valueOf(8), 9)));
        verifyNoInteractions(reviews, files);
    }

    @Test
    void loweringOnlyTheCounterKeepsReportsAndCanReleaseAllOrPartOfTheReservation() {
        issued(20, List.of(new NumberedReview(1L, "NB01-QC-P005", "VOID", 1L, 2, 3)));
        assertEquals(5, service.get("NB01").maxIssuedNo());
        for (int invalid : List.of(0, 4, 20, 999)) {
            assertThrows(ServiceException.class, () -> service.preview(adjustNext(20, invalid, null)));
        }
        var partial = service.preview(adjustNext(20, 8, null));
        assertEquals("NB01-QC-P009", partial.nextNo());
        assertTrue(partial.changes().isEmpty());
        var all = service.preview(adjustNext(20, 5, null));
        when(counters.updateLastNo(PROJECT, 20, 5)).thenReturn(1);
        var state = service.adjust(adjustNext(20, 5, all.token()));
        assertEquals(5, state.lastNo());
        assertEquals(5, state.maxIssuedNo());
        assertEquals("NB01-QC-P006", state.nextNo());
        verify(access).log(eq("调整下一号"), eq("NB01"), isNull(), isNull(), contains("末号 20 → 5"));
        verifyNoInteractions(reviews, files);
    }

    @Test
    void adjustmentRechecksTheIssuedMaximumAndTheCounterUnderLock() {
        issued(20, List.of(new NumberedReview(1L, "NB01-QC-P005", "CONFIRMED", 1L, 1, 1)));
        var preview = service.preview(adjustNext(20, 8, null));
        var request = adjustNext(20, 8, preview.token());
        // 回到相同的计数值，期间有报告发出，旧预览仍须失效。
        when(counters.selectLatestReportNo(PROJECT)).thenReturn("NB01-QC-P006", "NB01-QC-P009", "NB01-QC-P021");
        assertThrows(ServiceException.class, () -> service.adjust(request));
        assertThrows(ServiceException.class, () -> service.adjust(request));
        when(counters.lockCounter(PROJECT)).thenReturn(21);
        assertThrows(ServiceException.class, () -> service.adjust(request));
        verify(counters, never()).updateLastNo(any(), anyInt(), anyInt());
        verifyNoInteractions(reviews, files);
    }

    @Test
    void movingEarlierRequiresAcknowledgementAndMovesLowestFirstIncludingVoidReports() {
        var first = new NumberedReview(1L, "NB01/QC/P010", "CONFIRMED", 10L, 3, 5);
        var second = new NumberedReview(2L, "NB01-QC-P011", "VOID", 13L, 1, 3);
        var last = new NumberedReview(3L, "NB01-QC-P013", "CONFIRMED", 20L, 2, 2);
        issued(15, List.of(first, second, last));
        var preview = service.preview(shift(15, 8, null, false));
        assertEquals(-1, preview.offset());
        assertEquals(14, preview.lastNo());
        assertEquals("NB01-QC-P015", preview.nextNo());
        assertEquals(List.of("NB01-QC-P009", "NB01-QC-P010", "NB01-QC-P012"),
                preview.changes().stream().map(QualityOpeningService.Change::newNo).toList());
        assertThrows(ServiceException.class, () -> service.adjust(shift(15, 8, preview.token(), false)));
        verify(counters, never()).lockCounter(any());
        when(reviews.changeNumber(eq(124L), eq("NB01"), anyLong(), anyString(), anyString())).thenReturn(1);
        when(counters.updateLastNo(PROJECT, 15, 14)).thenReturn(1);
        when(counters.selectLatestReportNo(PROJECT)).thenReturn(last.reportNo(), "NB01-QC-P012");
        var state = service.adjust(shift(15, 8, preview.token(), true));
        assertEquals(preview.nextNo(), state.nextNo());
        assertEquals(12, state.maxIssuedNo());
        var order = inOrder(counters, reviews, files);
        order.verify(counters).lockCounter(PROJECT);
        order.verify(reviews).selectNumberedReviews(124L, "NB01", true);
        order.verify(reviews).changeNumber(124L, "NB01", 1L, first.reportNo(), "NB01-QC-P009");
        order.verify(reviews).changeNumber(124L, "NB01", 2L, second.reportNo(), "NB01-QC-P010");
        order.verify(reviews).changeNumber(124L, "NB01", 3L, last.reportNo(), "NB01-QC-P012");
        order.verify(files).invalidateReports(124L, List.of(1L, 2L, 3L));
        order.verify(counters).updateLastNo(PROJECT, 15, 14);
        verify(access).log(eq("编号前移"), eq("NB01"), eq(2L), isNull(), contains("P011 → NB01-QC-P010"));
        verify(access).log(eq("整体前移编号"), eq("NB01"), isNull(), isNull(), contains("已确认旧编号复用风险"));
    }

    @Test
    void maximumCounterCanMoveEarlierAndZeroMeansTheFirstReportStartsAtOne() {
        issued(999, List.of(new NumberedReview(1L, "NB01-QC-P002", "CONFIRMED", 1L, 1, 2),
                new NumberedReview(2L, "NB01-QC-P999", "VOID", 2L, 1, 4)));
        var preview = service.preview(shift(999, 0, null, false));
        assertEquals("NB01-QC-P001", preview.changes().get(0).newNo());
        assertEquals("NB01-QC-P999", preview.nextNo());
        for (int invalid : List.of(-1, 1, 2, 999)) {
            assertThrows(ServiceException.class, () -> service.preview(shift(999, invalid, null, false)));
        }
        assertThrows(ServiceException.class, () -> service.preview(
                new Request("NB01", 999, BigDecimal.TEN, "ADVANCE", null, null, false)));
    }

    @Test
    void staleOrOccupiedTargetsAreRejectedBeforeChangingAnyReport() {
        var original = new NumberedReview(1L, "NB01-QC-P010", "CONFIRMED", 5L, 2, 2);
        issued(10, List.of(original));
        var request = shift(10, 8, null, false);
        var preview = service.preview(request);
        var command = shift(10, 8, preview.token(), true);
        when(reviews.selectNumberedReviews(124L, "NB01", true)).thenReturn(
                List.of(new NumberedReview(1L, original.reportNo(), "CONFIRMED", 8L, 3, 3)));
        assertThrows(ServiceException.class, () -> service.adjust(command));
        when(reviews.selectNumberedReviews(124L, "NB01", true)).thenReturn(List.of(original));
        when(counters.selectShiftConflict(PROJECT, List.of("NB01-QC-P009"))).thenReturn("NB01-QC-P009");
        assertThrows(ServiceException.class, () -> service.preview(request));
        assertThrows(ServiceException.class, () -> service.adjust(command));
        verify(reviews, never()).changeNumber(anyLong(), anyString(), anyLong(), anyString(), anyString());
        verify(counters, never()).updateLastNo(any(), anyInt(), anyInt());
        verifyNoInteractions(files);
    }

    private static Request adjustNext(int current, int target, String token) {
        return new Request("NB01", current, BigDecimal.valueOf(target), "ADVANCE", token, "修正预留号", false);
    }

    private static Request shift(int current, int opening, String token, boolean confirmReuse) {
        return new Request("NB01", current, BigDecimal.valueOf(opening), "SHIFT", token, "核实历史末号", confirmReuse);
    }

    private void issued(int lastNo, List<NumberedReview> rows) {
        when(counters.selectLastNo(PROJECT)).thenReturn(lastNo);
        when(counters.lockCounter(PROJECT)).thenReturn(lastNo);
        when(counters.selectLatestReportNo(PROJECT)).thenReturn(rows.get(rows.size() - 1).reportNo());
        when(reviews.selectNumberedReviews(eq(124L), eq("NB01"), anyBoolean())).thenReturn(rows);
    }
}
