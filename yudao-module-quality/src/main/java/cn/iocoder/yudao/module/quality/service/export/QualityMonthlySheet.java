package cn.iocoder.yudao.module.quality.service.export;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

/** Reconstruct the blank monthly collection sheet. Never ship filled customer workbooks. */
final class QualityMonthlySheet {
    private final Sheet sheet;
    private final CellStyle centered, text, note;
    private final String period;
    private final boolean full;
    private final List<Map<String,Object>> reports;

    QualityMonthlySheet(Workbook book, LocalDate start, LocalDate end, boolean full, List<Map<String,Object>> reports) {
        sheet=book.createSheet("统计");
        this.reports=reports;
        this.full=full;
        period=start.getDayOfMonth()==1 && end.equals(YearMonth.from(start).atEndOfMonth())
                ? start.getYear()+"年"+start.getMonthValue()+"月" : start+" 至 "+end;
        centered=style(book,true,false);
        text=style(book,false,false);
        note=style(book,false,true);
        double[] widths={8.78,36.22,13,12,12,16.22,24.44,132.44,54,33.33};
        for(int i=0;i<widths.length;i++) sheet.setColumnWidth(i,(int)(widths[i]*256));
        sheet.setDefaultRowHeightInPoints(18);
        sheet.setFitToPage(true);
        sheet.getPrintSetup().setLandscape(true);
        sheet.getPrintSetup().setPaperSize(PrintSetup.A3_PAPERSIZE);
        sheet.getPrintSetup().setFitWidth((short)1);
        sheet.getPrintSetup().setFitHeight((short)0);
        sheet.createFreezePane(0,2);
    }

    private static CellStyle style(Workbook book,boolean center,boolean highlighted) {
        Font font=book.createFont();
        font.setFontName("等线");
        font.setFontHeightInPoints((short)11);
        font.setBold(highlighted);
        CellStyle s=book.createCellStyle();
        s.setFont(font);
        s.setBorderTop(BorderStyle.THIN); s.setBorderBottom(BorderStyle.THIN);
        s.setBorderLeft(BorderStyle.THIN); s.setBorderRight(BorderStyle.THIN);
        s.setAlignment(center?HorizontalAlignment.CENTER:HorizontalAlignment.LEFT);
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        s.setWrapText(true);
        if(highlighted) {
            s.setFillForegroundColor(IndexedColors.YELLOW.getIndex());
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        return s;
    }

    void write(List<Map<String,Object>> findings, String scope) {
        Row title=next(0);
        for(int i=1;i<=5;i++) title.createCell(i).setCellStyle(centered);
        title.getCell(1).setCellValue(period+" 质量指标相关数据统计");
        title.setHeightInPoints(60);
        sheet.addMergedRegion(new CellRangeAddress(0,0,1,5));
        Cell range = title.createCell(6);
        range.setCellStyle(text);
        String rule = full ? "报告数量按本类涉及的审核报告去重统计，含无发现报告。"
                : "涉及报告数量仅按本次导出的本类发现项去重统计，不含无发现报告。";
        range.setCellValue(scope + "\n" + rule + "同一报告可涉及多类，各类份数不可直接相加。");
        sheet.addMergedRegion(new CellRangeAddress(0,0,6,9));
        section("DTS","DTS",findings);
        section("REPORT","报告",findings);
        if(findings.stream().anyMatch(r->"OTHER".equals(r.get("findingType"))) ||
                reports.stream().anyMatch(r->involves(r,"OTHER"))) section("OTHER","其他",findings);
        if(full) manualRows();
    }

    private static boolean involves(Map<String,Object> r,String type) {
        return switch(type) {
            case "DTS" -> Boolean.TRUE.equals(r.get("dts"));
            case "REPORT" -> Boolean.TRUE.equals(r.get("rep"));
            default -> Boolean.TRUE.equals(r.get("folder")) || Boolean.TRUE.equals(r.get("other"));
        };
    }

    private void section(String type,String title,List<Map<String,Object>> findings) {
        Row header=next(9);
        String[] labels={"错误类型","来源","报告人","错误数量",full?"报告数量":"涉及报告数量","专题负责人","项目号","错误描述","回复"};
        for(int i=0;i<labels.length;i++) header.getCell(i).setCellValue(labels[i]);
        header.setHeightInPoints(32);
        Row qa=next(9);
        qa.getCell(0).setCellValue(title);
        qa.getCell(1).setCellValue("QA审计发现");
        Map<Object,List<Map<String,Object>>> byReport=new LinkedHashMap<>();
        for(var finding:findings) if(type.equals(finding.get("findingType")))
            byReport.computeIfAbsent(finding.get("reviewId"),id->new ArrayList<>()).add(finding);
        int first=sheet.getPhysicalNumberOfRows();
        int count=0;
        for(var group:byReport.values()) {
            int from=sheet.getPhysicalNumberOfRows();
            for(var r:group) {
                var row=next(9);
                if(row.getRowNum()==from) {
                    put(row,2,r.get("qcName"));
                    put(row,5,r.get("sdName"));
                    put(row,6,r.get("baseId"));
                }
                put(row,7,r.get("description"));
                put(row,8,r.get("reply"));
                count++;
            }
            for(int col:new int[]{2,5,6}) merge(from,sheet.getLastRowNum(),col);
        }
        if(count==0) next(9);
        Row qc=sheet.getRow(first);
        qc.getCell(1).setCellValue("QC审核发现");
        qc.getCell(3).setCellValue(count);
        merge(first,sheet.getLastRowNum(),1);
        merge(first,sheet.getLastRowNum(),3);
        merge(first,sheet.getLastRowNum(),4);
        Cell info=qc.createCell(9);
        info.setCellStyle(note);
        long total=reports.stream().filter(r->involves(r,type)).count();
        qc.getCell(4).setCellValue(full ? total : byReport.size());
        info.setCellValue((full?"审核报告："+total+" 份\n":"")+"有发现报告："+byReport.size()+" 份\n发现项："+count+" 条");
        qc.setHeightInPoints(Math.max(56f,qc.getHeightInPoints()));
        next(9).getCell(1).setCellValue("客户发现");
        next(9).getCell(1).setCellValue("自查发现");
        merge(qa.getRowNum(),sheet.getLastRowNum(),0);
        next(0);
    }

    private void manualRows() {
        Row header=next(8);
        String[] labels={"错误类型","来源","报告人","错误数量","报告数量","错误描述"};
        for(int i=0;i<labels.length;i++) header.getCell(i).setCellValue(labels[i]);
        header.setHeightInPoints(32);
        sheet.addMergedRegion(new CellRangeAddress(header.getRowNum(),header.getRowNum(),5,7));
        Row sample=next(8);
        sample.getCell(0).setCellValue("样本");
        sample.getCell(1).setCellValue(period+"收到样品总数量：");
        sample.setHeightInPoints(36);
        for(String label:List.of("受试者编号、访视点录入错误","接收日期录入错误","split录入错误","样品管状态（不含高脂溶血）录入错误","样本丢失数量")) {
            int from=sheet.getPhysicalNumberOfRows();
            for(String role:List.of("样品管理员","QC","QA")) {
                Row row=next(8);
                if(row.getRowNum()==from) row.getCell(1).setCellValue(label);
                row.getCell(2).setCellValue(role);
            }
            merge(from,sheet.getLastRowNum(),1);
        }
        merge(sample.getRowNum(),sheet.getLastRowNum(),0);
        Row reagent=next(8);
        reagent.getCell(0).setCellValue("试剂");
        reagent.getCell(1).setCellValue("标准品发生重大问题数量\n（例如：丢失、放错存储条件）");
        reagent.setHeightInPoints(48);
        Row kit=next(8);
        kit.getCell(1).setCellValue("贵重试剂盒 重大问题数量\n（贵重标准：单价>3000RMB\n例如：丢失、放错存储条件）");
        kit.setHeightInPoints(62);
        merge(reagent.getRowNum(),kit.getRowNum(),0);
        Row instrument=next(8);
        instrument.getCell(0).setCellValue("仪器");
        instrument.getCell(1).setCellValue("过期仪器出现在实验室");
    }

    private Row next(int columns) {
        Row row=sheet.createRow(sheet.getPhysicalNumberOfRows());
        for(int i=0;i<columns;i++) row.createCell(i).setCellStyle(i>=7?text:centered);
        return row;
    }

    private void merge(int from,int to,int col) {
        // Each section appends rows. Per-report columns (2,5,6) never overlap the
        // section columns (0,1,3,4). Let the layout test validate the whole sheet once
        // instead of having POI rescan every earlier region for every report.
        if (to > from) sheet.addMergedRegionUnsafe(new CellRangeAddress(from, to, col, col));
    }

    private void put(Row row,int col,Object value) {
        String content=Objects.toString(value,"");
        row.getCell(col).setCellValue(content);
        int width=(int)sheet.getColumnWidthInPixels(col);
        int lines=0;
        for(String part:content.split("\\R",-1))
            lines+=Math.max(1,(int)Math.ceil(part.codePoints().map(c->c<128?9:17).sum()/(double)width));
        row.setHeightInPoints(Math.max(row.getHeightInPoints(),Math.min(408,lines*18+5)));
    }
}
