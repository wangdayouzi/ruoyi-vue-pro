package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery.Filter;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

@Service
@RequiredArgsConstructor
public class QualityStatisticsExcelExporter {
    private final QualityQuery query;
    private final QualityAccess access;

    @Transactional(isolation=Isolation.REPEATABLE_READ,rollbackFor=Exception.class)
    public byte[] export(Filter request) throws IOException {
        Filter f=new Filter();
        BeanUtils.copyProperties(request,f);
        access.require("statistics:export");
        f.includeTrend=false;
        boolean full="FULL".equals(f.mode);
        if(!full && !"FINDINGS".equals(f.mode))
            throw invalidParamException("无效的导出范围");
        if(f.selectedFindings!=null && !"FINDINGS".equals(f.mode))
            throw invalidParamException("仅发现项明细支持勾选导出");
        var available=full ? List.of("monthly","summary","findings","reports") : List.of("monthly","findings");
        var selected=f.sheets==null ? available : Arrays.asList(f.sheets.split(",",-1));
        if(selected.isEmpty() || !available.containsAll(selected))
            throw invalidParamException("请选择有效的导出工作表");
        if(full) { f.keyword=null; f.findingType=null; }
        var findings=selected.contains("monthly") || selected.contains("findings") ? query.allFindings(f) : List.<Map<String,Object>>of();
        if(f.selectedFindings!=null && findings.size()!=new HashSet<>(f.selectedFindings).size())
            throw invalidParamException("所选记录已变化，请重新查询后勾选");
        var reports=full && (selected.contains("monthly") || selected.contains("reports")) ?query.allReports(f):List.<Map<String,Object>>of();
        var summary=selected.contains("summary") ?query.summary(f):Map.<String,Object>of();
        String scope=f.startDate+" 至 "+f.endDate+" · QC审核发现 · "+f.groupBy+
                " · 平台 "+Objects.toString(f.platformCode,"全部")+" · 项目ID "+Objects.toString(f.projectId,"全部")+
                " · SD "+Objects.toString(f.sdUserId,"全部")+" · QC "+Objects.toString(f.qcUserId,"全部")+
                " · "+Objects.toString(f.findingType,"")+" "+Objects.toString(f.keyword,"");
        access.log("导出"+f.mode,null,null,null,scope+" 工作表 "+selected+(f.selectedFindings==null?"":" 勾选 "+findings.size()+" 条"));
        return bytes(f,scope,summary,reports,findings,selected);
    }

    @SuppressWarnings("unchecked")
    private byte[] bytes(Filter filter,String scope,Map<String,Object> summary,List<Map<String,Object>> reports,
                        List<Map<String,Object>> findings,List<String> selected) throws IOException {
        try(var book=new XSSFWorkbook();var output=new ByteArrayOutputStream()) {
            if(selected.contains("monthly")) new QualityMonthlySheet(book,filter.startDate,filter.endDate,"FULL".equals(filter.mode),reports).write(findings);
            var header=style(book,IndexedColors.DARK_TEAL,true);
            var subtotal=style(book,IndexedColors.LIGHT_TURQUOISE,false);
            var normal=style(book,null,false);
            String title=scope+" · "+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
            if(!summary.isEmpty()) {
                var sheet=book.createSheet("质量指标汇总");
                row(sheet,header,"分组","审核报告数（份）","有发现（份）","无发现（份）","发现项（条）","项目数",
                        "DTS 涉及份数","DTS 有发现份数","DTS 条数","报告类涉及份数","报告类有发现份数","报告类条数",
                        "其他涉及份数","其他有发现份数","其他条数","待回复（份）","已回复（份）","无需回复（份）","逾期（份）");
                metrics(sheet,subtotal,"全部",(Map<String,Object>)summary.get("totals"));
                sheet.setRowSumsBelow(false);
                for(var g:(List<Map<String,Object>>)summary.get("groups")) {
                    metrics(sheet,subtotal,""+g.get("label"),g);
                    int first=sheet.getLastRowNum()+1;
                    for(var child:(List<Map<String,Object>>)g.getOrDefault("children",List.of()))
                        metrics(sheet,normal,"    "+child.get("label"),child);
                    if(sheet.getLastRowNum()>=first) sheet.groupRow(first,sheet.getLastRowNum());
                }
                layout(sheet,0,19,false);
                sheet.setColumnWidth(0,30*256);
                row(sheet,null,title);
            }
            if(selected.contains("findings")) {
                Sheet detail=book.createSheet("发现项明细");
                long hit=findings.stream().map(r->r.get("reviewId")).distinct().count();
                row(detail,null,"命中发现项 "+findings.size()+" 条，涉及报告 "+hit+" 份  · "+title);
                row(detail,header,"错误类型","来源","报告人","专题负责人","项目号","错误描述","回复","平台","报告编号","发现序号","审核对象","审核日期","发送日期","版本","报告回复状态","实际回复人","回复时间");
                for(var r:findings) row(detail,normal,category(r.get("findingType")),"QC审核发现",r.get("qcName"),r.get("sdName"),
                        r.get("baseId"),r.get("description"),r.get("reply"),r.get("platformName"),r.get("reportNo"),r.get("findingNo"),
                        r.get("content"),r.get("reviewDate"),r.get("sentDate"),r.get("versionNo"),r.get("replyStatus"),r.get("replyAuthor"),r.get("answeredAt"));
                layout(detail,1,17,true);
                detail.setColumnWidth(5,60*256);detail.setColumnWidth(6,48*256);detail.setColumnWidth(8,30*256);detail.setColumnWidth(10,40*256);
            }
            if(selected.contains("reports")) {
                Sheet list=book.createSheet("审核清单");
                row(list,null,title);
                row(list,header,"平台","项目号","报告编号","版本","SD","QC","审核日期","发送日期","涉及DTS","涉及报告","涉及记录本","涉及其他","有发现","DTS条数","报告类条数","其他条数","发现项总数","指定回复人","回复截止日期","回复状态","实际回复人","回复时间");
                for(var r:reports) row(list,normal,r.get("platformName"),r.get("baseId"),r.get("reportNo"),r.get("versionNo"),
                        r.get("sdName"),r.get("qcName"),r.get("reviewDate"),r.get("sentDate"),r.get("dts"),r.get("rep"),
                        r.get("folder"),r.get("other"),num(r,"findingCount")>0,r.get("dtsCount"),r.get("reportFindingCount"),
                        r.get("otherCount"),r.get("findingCount"),r.get("replyNames"),r.get("dueDate"),
                        r.get("replyStatus"),r.get("replyAuthor"),r.get("answeredAt"));
                if(reports.stream().anyMatch(r->!Objects.toString(r.get("legacyReply"),"").isBlank())) {
                    list.getRow(1).createCell(22).setCellValue("历史整份回复");
                    for(int i=0;i<reports.size();i++) list.getRow(i+2).createCell(22).setCellValue(Objects.toString(reports.get(i).get("legacyReply"),""));
                    list.setColumnWidth(22,50*256);
                }
                layout(list,1,list.getRow(1).getLastCellNum(),true);list.setColumnWidth(2,30*256);
            }
            book.write(output);
            return output.toByteArray();
        }
    }

    private static String category(Object value) {
        return "DTS".equals(value)?"DTS":"REPORT".equals(value)?"报告":"其他";
    }
    private static long num(Map<String,Object> data,String key) { return ((Number)data.get(key)).longValue(); }
    private static void metrics(Sheet sheet,CellStyle style,String name,Map<String,Object> r) {
        row(sheet,style,name,r.get("reportCount"),r.get("withFindingCount"),num(r,"reportCount")-num(r,"withFindingCount"),
                r.get("findingCount"),r.get("projectCount"),r.get("dtsReports"),r.get("dtsWith"),r.get("dtsCount"),
                r.get("reportReports"),r.get("reportWith"),r.get("reportFindingCount"),
                r.get("otherReports"),r.get("otherWith"),r.get("otherCount"),r.get("pendingCount"),r.get("answeredCount"),r.get("exemptCount"),r.get("overdueCount"));
    }
    private static CellStyle style(Workbook b,IndexedColors color,boolean dark) {
        var s=b.createCellStyle();
        s.setWrapText(true);
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        if(color!=null) {
            s.setFillForegroundColor(color.getIndex());s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var font=b.createFont();font.setBold(true);
            if(dark) font.setColor(IndexedColors.WHITE.getIndex());
            s.setFont(font);
        }
        return s;
    }
    private static void row(Sheet sheet,CellStyle style,Object... values) {
        Row row=sheet.createRow(sheet.getPhysicalNumberOfRows());
        for(int i=0;i<values.length;i++) {
            var cell=row.createCell(i);
            if(style!=null) cell.setCellStyle(style);
            if(values[i] instanceof Number n) cell.setCellValue(n.doubleValue());
            else if(values[i] instanceof Boolean flag) cell.setCellValue(flag?"是":"否");
            else cell.setCellValue(Objects.toString(values[i],""));
        }
    }
    private static void layout(Sheet sheet,int header,int columns,boolean filter) {
        sheet.createFreezePane(1,header+1);
        sheet.setDefaultColumnWidth(18);
        sheet.getRow(header).setHeightInPoints(34);
        if(filter) sheet.setAutoFilter(new CellRangeAddress(header,sheet.getLastRowNum(),0,columns-1));
    }
}
