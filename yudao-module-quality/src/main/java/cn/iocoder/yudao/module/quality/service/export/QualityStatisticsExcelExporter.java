package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery.ExportData;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.module.system.service.tenant.CompanyTenantAccountScope.SHANGHAI_TENANT_ID;

@Service
@RequiredArgsConstructor
public class QualityStatisticsExcelExporter {

    private static final DateTimeFormatter EXPORT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final QualityQuery query;
    private final QualityAccess access;

    public byte[] export(QualityQueryReqVO request) throws IOException {
        ExportData data = query.exportData(request);
        var filter = data.filter();
        String scope = describe(data);
        byte[] result = render(data, scope);
        access.log("导出" + filter.getMode(), null, null, null, scope + " 工作表 " + data.sheets());
        return result;
    }

    private String describe(ExportData data) {
        var filter = data.filter();
        var parts = new ArrayList<String>();
        parts.add("发送日期 " + filter.getStartDate() + " 至 " + filter.getEndDate());
        if ("FULL".equals(filter.getMode())) {
            parts.add("当前范围全部有效报告");
        } else if (filter.getSelectedFindings() != null) {
            parts.add("仅勾选的 " + data.findings().size() + " 条发现项");
        } else {
            parts.add("仅筛选命中的 " + data.findings().size() + " 条发现项");
        }
        String scopeLabel = switch (Objects.toString(filter.findingScope(), "")) {
            case "OPEN" -> "FULL".equals(filter.getMode()) ? "未全部回复" : "未回复";
            case "ANSWERED" -> "已回复";
            case "DEFERRED" -> "已登记延期";
            case "DEFERRING" -> "已延期，待回复";
            case "PAST_EXPECTED" -> "超过预计完成日期仍未回复";
            case "PENDING" -> "仅逾期未回复";
            case "MISSING_DELAY" -> "待补延期信息";
            default -> "";
        };
        if (!scopeLabel.isEmpty()) parts.add(("FULL".equals(filter.getMode()) ? "报告范围 " : "发现项范围 ") + scopeLabel);
        var first = !data.findings().isEmpty() ? data.findings().get(0)
                : !data.reports().isEmpty() ? data.reports().get(0) : Map.of();
        if (hasText(filter.getPlatformCode())) {
            parts.add("平台 " + Objects.toString(first.get("platformName"), filter.getPlatformCode()));
        }
        if (hasText(filter.getBaseId())) parts.add("项目号 " + filter.getBaseId());
        if (filter.getSdUserId() != null) parts.add("SD " + Objects.toString(first.get("sdName"), filter.getSdUserId().toString()));
        if (filter.getQcUserId() != null) parts.add("QC " + Objects.toString(first.get("qcName"), filter.getQcUserId().toString()));
        if (filter.getSubmittedOnTime() != null) {
            int days = access.tenant() == SHANGHAI_TENANT_ID ? 10 : 7;
            parts.add("记录 " + days + " 个工作日内提交 " + filter.getSubmittedOnTime().getLabel());
        }
        if (filter.getReviewedOnTime() != null) {
            parts.add("QC 15 个工作日内审核 " + filter.getReviewedOnTime().getLabel());
        }
        if (filter.getPagesMatch() != null) parts.add("打印页数匹配 " + filter.getPagesMatch().getLabel());
        if (hasText(filter.getReplyStatus())) parts.add("报告回复状态 " + filter.getReplyStatus());
        if (hasText(filter.getFindingType())) parts.add("类别 " + category(filter.getFindingType()));
        if (hasText(filter.getKeyword())) parts.add("描述包含「" + filter.getKeyword() + "」");
        return String.join(" · ", parts);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private byte[] render(ExportData data, String scope) throws IOException {
        try (var book = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var filter = data.filter();
            if (data.sheets().contains("monthly")) {
                new QualityMonthlySheet(book, filter.getStartDate(), filter.getEndDate(),
                        "FULL".equals(filter.getMode()), data.reports()).write(data.findings(), scope);
            }
            var header = style(book, IndexedColors.DARK_TEAL, true);
            var normal = style(book, null, false);
            String title = scope + " · QC审核发现 · 导出于 " + LocalDateTime.now().format(EXPORT_TIME);
            if (data.sheets().contains("summary")) {
                writeSummary(book, title, header, normal, data.summary(), filter.getGroupBy());
            }
            if (data.sheets().contains("findings")) {
                writeFindings(book, title, header, normal, data.findings());
            }
            if (data.sheets().contains("reports")) {
                writeReports(book, title, header, normal, data.reports());
            }
            book.write(output);
            return output.toByteArray();
        }
    }

    @SuppressWarnings("unchecked")
    private void writeSummary(Workbook book, String title, CellStyle header, CellStyle normal,
                              Map<String, Object> summary, String groupBy) {
        var subtotal = style(book, IndexedColors.LIGHT_TURQUOISE, false);
        var sheet = book.createSheet("质量指标汇总");
        title(sheet, title, normal);
        String groupLabel = switch (groupBy) {
            case "PROJECT" -> "项目号";
            case "MONTH" -> "月份";
            case "SD", "QC" -> groupBy;
            default -> "平台 / 项目号";
        };
        row(sheet, header, groupLabel, "审核报告数（份）", "有发现（份）", "无发现（份）", "发现项（条）", "项目数",
                "DTS 涉及份数", "DTS 有发现份数", "DTS 条数", "报告类涉及份数", "报告类有发现份数", "报告类条数",
                "其他涉及份数", "其他有发现份数", "其他条数", "待回复（份）", "已回复（份）", "无需回复（份）", "逾期未回复（份）", "部分回复（份）", "已登记延期（份）",
                "未全部回复（份）", "已延期，待回复（份）", "超过预计完成日期未回复（份）");
        metrics(sheet, subtotal, "全部", (Map<String, Object>) summary.get("totals"));
        sheet.setRowSumsBelow(false);
        for (var group : (List<Map<String, Object>>) summary.get("groups")) {
            metrics(sheet, subtotal, String.valueOf(group.get("label")), group);
            int first = sheet.getLastRowNum() + 1;
            for (var child : (List<Map<String, Object>>) group.getOrDefault("children", List.of())) {
                metrics(sheet, normal, "    " + child.get("label"), child);
            }
            if (sheet.getLastRowNum() >= first) {
                sheet.groupRow(first, sheet.getLastRowNum());
            }
        }
        layout(sheet, 1, false);
        sheet.setColumnWidth(0, 30 * 256);
        sheet.setColumnWidth(23, 30 * 256);
    }

    private void writeFindings(Workbook book, String title, CellStyle header, CellStyle normal,
                               List<Map<String, Object>> findings) {
        Sheet detail = book.createSheet("发现项明细");
        long reports = findings.stream().map(r -> r.get("reviewId")).distinct().count();
        title(detail, "命中发现项 " + findings.size() + " 条，涉及报告 " + reports + " 份  · " + title, normal);
        row(detail, header, "错误类型", "来源", "报告人", "专题负责人", "项目号", "错误描述", "回复", "平台",
                "报告编号", "发现序号", "审核对象", "审核日期", "发送日期", "版本", "报告回复状态", "发现项回复人", "发现项回复时间",
                "当前是否逾期", "预计完成日期", "延期原因", "首次回复时间", "回复截止日期", "超过预计完成日期未回复", "已登记延期",
                "发现项回复状态");
        for (var r : findings) {
            row(detail, normal, category(r.get("findingType")), "QC审核发现", r.get("qcName"), r.get("sdName"),
                    r.get("baseId"), r.get("description"), r.get("reply"), r.get("platformName"), r.get("reportNo"),
                    r.get("findingNo"), r.get("content"), r.get("reviewDate"), r.get("sentDate"), r.get("versionNo"),
                    r.get("replyStatus"), r.get("replyAuthor"), r.get("answeredAt"),
                    r.get("findingOverdue"), r.get("expectedDate"), r.get("overdueReason"), r.get("firstAnsweredAt"),
                    r.get("dueDate"), r.get("expectedDatePassed"), r.get("findingDeferred"), findingStatus(r));
        }
        layout(detail, 1, true);
        detail.setColumnWidth(5, 60 * 256);
        detail.setColumnWidth(6, 48 * 256);
        detail.setColumnWidth(8, 30 * 256);
        detail.setColumnWidth(10, 40 * 256);
        detail.setColumnWidth(16, 24 * 256);
        detail.setColumnWidth(19, 42 * 256);
        detail.setColumnWidth(20, 24 * 256);
        detail.setColumnWidth(22, 24 * 256);
    }

    private static String findingStatus(Map<String, Object> row) {
        if (row.get("firstAnsweredAt") != null) return "已回复";
        if (Boolean.TRUE.equals(row.get("findingDeferred"))) return "已延期，待回复";
        return Boolean.TRUE.equals(row.get("findingOverdue")) ? "逾期未回复" : "待回复";
    }

    private void writeReports(Workbook book, String title, CellStyle header, CellStyle normal,
                              List<Map<String, Object>> reports) {
        Sheet sheet = book.createSheet("审核清单");
        title(sheet, title, normal);
        row(sheet, header, "平台", "项目号", "报告编号", "版本", "SD", "QC", "审核日期", "发送日期", "涉及DTS",
                "涉及报告", "涉及记录本", "涉及其他", "有发现", "DTS条数", "报告类条数", "其他条数", "发现项总数",
                "指定回复人", "回复截止日期", "回复状态", "最近回复人", "最近回复时间", "回复进度", "已登记延期（条）",
                "逾期未回复（条）", "已延期，待回复（条）", "超过预计完成日期未回复（条）");
        for (var r : reports) {
            long count = num(r, "findingCount");
            row(sheet, normal, r.get("platformName"), r.get("baseId"), r.get("reportNo"), r.get("versionNo"),
                    r.get("sdName"), r.get("qcName"), r.get("reviewDate"), r.get("sentDate"), r.get("dts"), r.get("rep"),
                    r.get("folder"), r.get("other"), count > 0, r.get("dtsCount"), r.get("reportFindingCount"),
                    r.get("otherCount"), count, r.get("replyNames"), r.get("dueDate"), r.get("replyStatus"),
                    r.get("replyAuthor"), r.get("answeredAt"), count == 0 ? "—" : r.get("repliedCount") + "/" + count,
                    r.get("deferredCount"), r.get("latePendingCount"), r.get("deferredPendingCount"), r.get("pastExpectedCount"));
        }
        if (reports.stream().anyMatch(r -> !Objects.toString(r.get("legacyReply"), "").isBlank())) {
            int legacyColumn = sheet.getRow(1).getLastCellNum();
            Cell heading = sheet.getRow(1).createCell(legacyColumn);
            heading.setCellStyle(header);
            heading.setCellValue("历史整份回复");
            for (int i = 0; i < reports.size(); i++) {
                Cell cell = sheet.getRow(i + 2).createCell(legacyColumn);
                cell.setCellStyle(normal);
                cell.setCellValue(Objects.toString(reports.get(i).get("legacyReply"), ""));
            }
            sheet.setColumnWidth(legacyColumn, 50 * 256);
        }
        layout(sheet, 1, true);
        sheet.setColumnWidth(2, 30 * 256);
        sheet.setColumnWidth(21, 24 * 256);
        sheet.setColumnWidth(26, 30 * 256);
    }

    private static String category(Object value) {
        return switch (Objects.toString(value, "")) {
            case "DTS" -> "DTS";
            case "REPORT" -> "报告";
            default -> "其他";
        };
    }

    private static long num(Map<String, Object> data, String key) {
        return ((Number) data.get(key)).longValue();
    }

    private static void metrics(Sheet sheet, CellStyle style, String name, Map<String, Object> r) {
        row(sheet, style, name, r.get("reportCount"), r.get("withFindingCount"),
                num(r, "reportCount") - num(r, "withFindingCount"), r.get("findingCount"), r.get("projectCount"),
                r.get("dtsReports"), r.get("dtsWith"), r.get("dtsCount"),
                r.get("reportReports"), r.get("reportWith"), r.get("reportFindingCount"),
                r.get("otherReports"), r.get("otherWith"), r.get("otherCount"), r.get("pendingCount"),
                r.get("answeredCount"), r.get("exemptCount"), r.get("overdueCount"), r.get("partialCount"),
                r.get("deferredReportCount"), r.get("openReportCount"), r.get("deferringReportCount"),
                r.get("pastExpectedReportCount"));
    }

    private static void title(Sheet sheet, String title, CellStyle style) {
        row(sheet, style, title);
        sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 8));
        sheet.getRow(0).setHeightInPoints(52);
    }

    private static CellStyle style(Workbook book, IndexedColors color, boolean dark) {
        var style = book.createCellStyle();
        style.setWrapText(true);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        if (color != null) {
            style.setFillForegroundColor(color.getIndex());
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var font = book.createFont();
            font.setBold(true);
            if (dark) {
                font.setColor(IndexedColors.WHITE.getIndex());
            }
            style.setFont(font);
        }
        return style;
    }

    private static void row(Sheet sheet, CellStyle style, Object... values) {
        Row row = sheet.createRow(sheet.getPhysicalNumberOfRows());
        for (int i = 0; i < values.length; i++) {
            var cell = row.createCell(i);
            if (style != null) {
                cell.setCellStyle(style);
            }
            if (values[i] instanceof Number number) {
                cell.setCellValue(number.doubleValue());
            } else if (values[i] instanceof Boolean flag) {
                cell.setCellValue(flag ? "是" : "否");
            } else {
                cell.setCellValue(Objects.toString(values[i], ""));
            }
        }
    }

    private static void layout(Sheet sheet, int header, boolean filter) {
        sheet.createFreezePane(1, header + 1);
        sheet.setDefaultColumnWidth(18);
        Row heading = sheet.getRow(header);
        heading.setHeightInPoints(34);
        if (filter) {
            sheet.setAutoFilter(new CellRangeAddress(header, sheet.getLastRowNum(), 0, heading.getLastCellNum() - 1));
        }
    }
}
