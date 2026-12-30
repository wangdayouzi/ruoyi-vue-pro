package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.QualityStatisticsExcelExporter;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityStatisticsExcelTest {
    @Test
    void findingStatusAndReportProgressAreDistinctInTheExport() throws IOException {
        var query = mock(QualityQuery.class);
        var exporter = new QualityStatisticsExcelExporter(query, mock(QualityAccess.class));
        var filter = new QualityQueryReqVO().setMode("FINDINGS").setReplyStatus("部分回复")
                .setStartDate(LocalDate.of(2026, 12, 1)).setEndDate(LocalDate.of(2026, 12, 31));
        for (String type : List.of("ANSWERED", "PAST_EXPECTED")) {
            boolean answered = type.equals("ANSWERED");
            filter.setOverdueType(type);
            var row = new java.util.HashMap<String, Object>();
            row.put("reviewId", 41L);
            row.put("replyStatus", "部分回复");
            row.put("findingDeferred", true);
            row.put("expectedDatePassed", !answered);
            if (answered) row.put("firstAnsweredAt", "2026-12-24 10:00:00");
            when(query.exportData(filter)).thenReturn(new QualityQuery.ExportData(filter, Set.of("findings"),
                    Map.of(), List.of(), List.of(row)));
            try (var book = new XSSFWorkbook(new ByteArrayInputStream(exporter.export(filter)))) {
                var sheet = book.getSheet("发现项明细");
                var title = sheet.getRow(0).getCell(0).getStringCellValue();
                assertTrue(title.contains("报告回复状态 部分回复"));
                assertTrue(title.contains(answered ? "发现项范围 已回复" : "发现项范围 超过预计完成日期仍未回复"));
                assertEquals("部分回复", sheet.getRow(2).getCell(14).getStringCellValue());
                assertEquals(answered ? "否" : "是", sheet.getRow(2).getCell(22).getStringCellValue());
                assertEquals(answered ? "已回复" : "已延期，待回复", sheet.getRow(2).getCell(24).getStringCellValue());
            }
        }
    }

    @Test
    void monthlyReportIdentifiesFullFilteredAndSelectedCounts() throws IOException {
        var query = mock(QualityQuery.class);
        var exporter = new QualityStatisticsExcelExporter(query, mock(QualityAccess.class));
        List<Map<String, Object>> reports = List.of(Map.of("dts", true), Map.of("dts", true));
        List<Map<String, Object>> findings = List.of(
                Map.of("reviewId", 41, "findingType", "DTS", "description", "a"),
                Map.of("reviewId", 41, "findingType", "DTS", "description", "b"));
        for (String scope : List.of("FULL", "FILTERED", "SELECTED")) {
            boolean full = scope.equals("FULL");
            boolean selected = scope.equals("SELECTED");
            var filter = new QualityQueryReqVO()
                    .setStartDate(LocalDate.of(2026, 11, 1)).setEndDate(LocalDate.of(2026, 11, 30))
                    .setBaseId("NB001").setMode(full ? "FULL" : "FINDINGS")
                    .setOverdueType(full ? null : "MISSING_DELAY")
                    .setSelectedFindings(selected ? List.of("1:1", "1:2") : null);
            when(query.exportData(filter)).thenReturn(new QualityQuery.ExportData(filter, Set.of("monthly"),
                    Map.of(), full ? reports : List.of(), findings));
            try (var book = new XSSFWorkbook(new ByteArrayInputStream(exporter.export(filter)))) {
                var sheet = book.getSheet("统计");
                sheet.validateMergedRegions();
                String note = sheet.getRow(0).getCell(6).getStringCellValue();
                assertTrue(note.contains("2026-11-01 至 2026-11-30"));
                assertTrue(note.contains("项目号 NB001"));
                assertTrue(note.contains(full ? "全部有效报告" : selected ? "仅勾选" : "仅筛选"));
                assertEquals(!full, note.contains("待补延期信息"));
                assertEquals(full ? "报告数量" : "涉及报告数量", sheet.getRow(1).getCell(4).getStringCellValue());
                assertEquals(2, sheet.getRow(3).getCell(3).getNumericCellValue());
                assertEquals(full ? 2 : 1, sheet.getRow(3).getCell(4).getNumericCellValue());
            }
        }
    }
}
