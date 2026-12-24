package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.biz.system.dict.dto.DictDataRespDTO;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.infra.service.number.NumberRuleService;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.*;
import cn.iocoder.yudao.module.quality.service.review.*;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.reagent.api.item.ReagentItemApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import cn.iocoder.yudao.module.system.api.dict.DictDataApi;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityFlowTest {
    private static ReviewForm form(Long project,String day,String... types) {
        var items=new ArrayList<Item>();
        var findings=new ArrayList<Finding>();
        boolean folder=project==2L;
        for(String type:folder ? List.of("FOLDER"):types.length==0 ? List.of("DTS"):List.of("DTS","DTS","REPORT"))
            items.add(new Item(UUID.randomUUID(),type,type.equals("FOLDER")?"研究记录本第 2 册":"分析批 "+(items.size()+1)));
        for(String type:types) findings.add(new Finding(UUID.randomUUID(),
                items.stream().filter(x->x.itemType().equals(type) || folder).findFirst().orElseThrow().itemKey(),
                type,"发现 "+(findings.size()+1)+"：时间记录有误 & <检查>",findings.isEmpty()?"已核对原始记录，完成更正。":null));
        return new ReviewForm(project,folder?"FLOW":"IMMUNE",1L,2L,day,day,"2026-12-31",
                folder?false:null,folder?"补交记录":null,folder?true:null,null,folder?false:null,folder?"缺第 6 页":null,
                !findings.isEmpty(),items,findings,
                findings.isEmpty()?null:new Response(false,List.of(),null,false,null,null,null,null));
    }

    private static void sample(String file,byte[] bytes) throws IOException {
        if(System.getenv("QC_TEST_OUTPUT")!=null) Files.write(Path.of(System.getenv("QC_TEST_OUTPUT"),file),bytes);
    }
    @Test void wordBranches() throws Exception {
        for(boolean yes:List.of(true,false)) {
            var f=yes?form(2L,"2026-11-05","OTHER","OTHER"):form(1L,"2026-11-05");
            f.validate();
            var bytes=new QualityReviewWordRenderer().render("v6",new Snapshot(f,"24BAS0001",1,"流式","测试负责人","测试审查员"),"24BAS0001/QC/P001");
            sample(yes?"findings.docx":"none.docx",bytes);
            try(var z=new ZipInputStream(new ByteArrayInputStream(bytes))) {
                String xml="";
                for(ZipEntry e;(e=z.getNextEntry())!=null;) if(e.getName().equals("word/document.xml"))
                    xml=new String(z.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(xml.contains("☑"));
                assertTrue(xml.contains(f.dueDate()));
                assertTrue(xml.contains("24BAS0001/QC/P001") && xml.contains("Signature"));
                assertEquals(yes,xml.contains("缺第 6 页"));
                assertEquals(yes,xml.contains("2．发现 2"));
                assertEquals(yes?2:0,xml.split("Response",-1).length-1);
                if(yes) assertTrue(xml.indexOf("已核对原始记录")>xml.indexOf("1．发现 1")
                        && xml.indexOf("已核对原始记录")<xml.indexOf("2．发现 2"));
                assertFalse(xml.contains("若无发现项"));
            }
        }
    }
    @Test void rejectUnknownTemplateAndDetectChangedFindings() {
        var original=form(1L,"2026-11-05","DTS","DTS");
        var snap=new Snapshot(original,"24BAS0001",1,"免疫","负责人","检查员");
        assertThrows(RuntimeException.class,()->new QualityReviewWordRenderer().render("v7",snap,"24BAS0001/QC/P001"));
        var reordered=new ArrayList<>(original.findings());
        Collections.reverse(reordered);
        assertTrue(original.sameReplyContent(original.withFindings(reordered)));
        var first=reordered.get(0);
        reordered.set(0,new Finding(first.findingKey(),first.itemKey(),first.findingType(),"更正发现项",first.reply()));
        assertFalse(original.sameReplyContent(original.withFindings(reordered)));
        assertFalse(original.sameReplyContent(original.withFindings(List.of(original.findings().get(0)))));
    }

    @Test void optionalChecksForDts() {
        var f=form(1L,"2026-11-05");
        f.validate();
        var checked=form(2L,"2026-11-05");
        checked.items().clear();
        checked.items().addAll(f.items());
        checked.validate();
        f.items().clear();
        f.items().add(new Item(UUID.randomUUID(),"FOLDER","研究记录本"));
        assertThrows(RuntimeException.class,()->f.validate());
    }

    @Test void stableKeysAndChecks() {
        var f=form(1L,"2026-11-05","DTS","DTS");
        assertThrows(RuntimeException.class,()->f.withResponse(null).validate());
        var b=form(1L,"2026-11-05");
        b.items().clear(); b.items().addAll(f.items());
        var old=f.findings().get(1);
        b.findings().add(new Finding(old.findingKey(),old.itemKey(),"DTS","修改"));
        b.findings().add(new Finding(UUID.randomUUID(),old.itemKey(),"DTS","新增"));
        var changes=ReviewDiff.compare(f,b);
        assertTrue(changes.stream().map(ReviewDiff.Change::action).toList().containsAll(List.of("新增","删除","修改","排序")));
        assertThrows(RuntimeException.class,()->b.validate());
        f.items().clear();
        assertThrows(RuntimeException.class,()->f.validate());
    }

    JdbcTemplate db;
    QualityReviewService service;
    QualityAccess access;
    TransactionTemplate tx;
    private Result write(String action,Command c) {
        return tx.execute(status->service.write(action,c));
    }
    private Command cmd(Result r,ReviewForm f) {
        return new Command(UUID.randomUUID(),r==null?null:r.reviewId(),r==null?null:r.draftId(),
                r==null?null:r.lockVersion(),r==null?null:r.versionId(),"测试修改",f);
    }
    private Result create(ReviewForm f) {
        var saved=write("save-draft",cmd(null,f));
        var confirm=cmd(saved,null);
        var result=write("confirm",confirm);
        assertEquals(result,write("confirm",confirm));
        return result;
    }

    // Only run against a disposable local schema with the QC rule for tenant 1.
    @Test @EnabledIfEnvironmentVariable(named="QC_TEST_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void postgresFlow() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("QC_TEST_URL"),"postgres","");
        db=new JdbcTemplate(ds);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM quality_review",Integer.class),
                "QC_TEST_URL must point to an empty, disposable QC test database");
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        TenantContextHolder.setTenantId(1L);
        access=spy(new QualityAccess(null,null,db));
        doReturn(1L).when(access).actor();
        doReturn(true).when(access).can(anyString());
        doReturn(false).when(access).all(anyString());
        var projects=mock(ReagentItemApi.class);
        when(projects.get(anyLong())).thenAnswer(inv->new ReagentItemApi.Item(inv.getArgument(0),"24BAS000"+inv.getArgument(0),1,"","",0));
        var user=mock(AdminUserApi.class);
        var u=new AdminUserRespDTO();u.setNickname("模拟人员");u.setStatus(0);
        when(user.getUser(anyLong())).thenReturn(u);
        var dict=mock(DictDataApi.class);
        var p=new DictDataRespDTO();p.setValue("IMMUNE");p.setLabel("免疫");p.setStatus(0);
        var q=new DictDataRespDTO();q.setValue("FLOW");q.setLabel("流式");q.setStatus(0);
        when(dict.getDictDataList(anyString())).thenReturn(List.of(p,q));
        var numbers=new NumberRuleService();
        ReflectionTestUtils.setField(numbers,"jdbc",db);
        service=new QualityReviewService(db,access,projects,dict,user,numbers);
        var query=new QualityQuery(access,db);
        var filter=new QualityQuery.Filter();
        filter.startDate=LocalDate.parse("2026-11-01");filter.endDate=LocalDate.parse("2026-11-30");
        try {
            when(projects.hasOtherActiveProject(1L,"24BAS0001")).thenReturn(true);
            var duplicate=write("save-draft",cmd(null,form(1L,"2026-11-05")));
            var duplicateError=assertThrows(RuntimeException.class,()->write("confirm",cmd(duplicate,null)));
            assertTrue(duplicateError.getMessage().contains("多个启用项目"));
            write("discard-draft",cmd(duplicate,null));
            when(projects.hasOtherActiveProject(1L,"24BAS0001")).thenReturn(false);
            var a=create(form(1L,"2026-11-05","DTS","DTS","DTS","REPORT"));
            assertEquals("24BAS0001/QC/P001",a.reportNo());
            assertEquals("24BAS0001/QC/P002",create(form(1L,"2026-11-06")).reportNo());
            assertEquals("24BAS0002/QC/P001",create(form(2L,"2026-11-07","OTHER")).reportNo());
            assertEquals(3L,query.reviews(filter).getTotal());
            assertEquals(5L,query.details(filter).getTotal());
            var out=new QualityStatisticsExcelExporter(query,access).export(filter);
            sample("quality.xlsx",out);
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(out))) {
                assertEquals(4,wb.getNumberOfSheets());
                var monthly=wb.getSheetAt(0);
                assertEquals("统计",monthly.getSheetName());
                assertEquals("2026年11月 质量指标相关数据统计",monthly.getRow(0).getCell(1).getStringCellValue());
                assertEquals("报告数量",monthly.getRow(1).getCell(4).getStringCellValue());
                assertEquals(2,monthly.getRow(3).getCell(4).getNumericCellValue());
                assertTrue(monthly.getMergedRegions().stream().anyMatch(r->r.formatAsString().equals("E4:E6")));
                assertEquals(3,monthly.getRow(3).getCell(3).getNumericCellValue());
                assertEquals("已核对原始记录，完成更正。",monthly.getRow(3).getCell(8).getStringCellValue());
                assertEquals("",monthly.getRow(4).getCell(8).getStringCellValue());
                assertTrue(monthly.getMergedRegions().stream().anyMatch(r->r.formatAsString().equals("G4:G6")));
                assertEquals("仪器",monthly.getRow(monthly.getLastRowNum()).getCell(0).getStringCellValue());
                var total=wb.getSheet("质量指标汇总").getRow(1);
                int[] expected={3,2,1,5,2,2,1,3,1,1,1,1,1,1};
                for(int j=0;j<expected.length;j++) assertEquals(expected[j],total.getCell(j+1).getNumericCellValue());
                assertEquals(7,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
                assertEquals(5,wb.getSheet("审核清单").getPhysicalNumberOfRows());
            }
            var converter=mock(cn.iocoder.yudao.framework.document.OfficeConverter.class);
            when(converter.toPdf(any(byte[].class),eq("docx"))).thenReturn("%PDF-test".getBytes());
            var api=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                    new cn.iocoder.yudao.module.quality.controller.admin.review.QualityReviewController(
                            service,query,new QualityReviewWordRenderer(),access,converter),
                    new cn.iocoder.yudao.module.quality.controller.admin.statistics.QualityStatisticsController(
                            query,new QualityStatisticsExcelExporter(query,access))).build();
            var mvc=org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/quality/statistics/summary").param("startDate","2026-11-01").param("endDate","2026-11-30");
            api.perform(mvc).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.totals.findingCount").value(5));
            api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/quality/review/get")
                     .param("reviewId",a.reviewId().toString()))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.version.snapshot.baseId").value("24BAS0001"));
            for(String group:List.of("SD","QC","PROJECT","MONTH","PLATFORM_PROJECT")) {
                filter.groupBy=group;
                assertFalse(((List<?>)query.summary(filter).get("groups")).isEmpty());
            }
            filter.findingType="DTS";filter.platformCode="IMMUNE";
            assertEquals(3L,query.details(filter).getTotal());
            filter.sheets="summary,reports";
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(2,wb.getNumberOfSheets());
                assertNotNull(wb.getSheet("审核清单"));
                assertNotNull(wb.getSheet("质量指标汇总"));
            }
            filter.sheets=null;
            filter.mode="UNKNOWN";
            assertThrows(RuntimeException.class,()->new QualityStatisticsExcelExporter(query,access).export(filter));
            filter.mode="FINDINGS";
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(2,wb.getNumberOfSheets());
                assertEquals(1,wb.getSheet("统计").getRow(3).getCell(4).getNumericCellValue());
                assertEquals(5,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
            }
            var hit=query.allFindings(filter).get(0);
            filter.selectedFindings=List.of(hit.get("versionId")+":"+hit.get("findingNo"));
            filter.sheets="findings";
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(1,wb.getNumberOfSheets());
                assertEquals(3,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
            }
            filter.keyword="不存在的描述";
            assertThrows(RuntimeException.class,()->new QualityStatisticsExcelExporter(query,access).export(filter));
            filter.selectedFindings=null;filter.keyword=null;filter.sheets=null;
            filter.findingType=null;filter.platformCode=null;
            var replyForm=service.detail(a.reviewId(),null,null).version().snapshot().form();
            var line=replyForm.findings().get(1);
            replyForm.findings().set(1,new Finding(line.findingKey(),line.itemKey(),line.findingType(),line.description(),"已确认第二项"));
            var revised=write("update-confirmed",new Command(UUID.randomUUID(),a.reviewId(),null,a.lockVersion(),a.versionId(),null,replyForm));
            assertThrows(RuntimeException.class,()->write("update-confirmed",cmd(a,replyForm)));
            assertNull(revised.draftId());
            var word=api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString())).andReturn().getResponse();
            assertTrue(word.getContentType().contains("wordprocessingml"));
            var pdf=api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString()).param("format","pdf")).andReturn().getResponse();
            assertEquals("application/pdf",pdf.getContentType());
            assertTrue(pdf.getHeader("Content-Disposition").contains("-V2.pdf"));
            var historical=api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString()).param("versionId",a.versionId().toString()).param("format","pdf"))
                    .andReturn().getResponse();
            assertEquals("application/pdf",historical.getContentType());
            assertFalse(historical.getHeader("Content-Disposition").contains("-V2"));
            verify(converter,times(2)).toPdf(argThat((byte[] data)->data[0]=='P' && data[1]=='K'),eq("docx"));
            assertEquals(a.reportNo(),revised.reportNo());
            assertEquals("回复",service.diff(a.reviewId(),revised.versionId(),null).get(0).field());
            assertEquals(5L,query.details(filter).getTotal());
            assertNull(service.detail(a.reviewId(),a.versionId(),null).version().snapshot().form().findings().get(1).reply());
            var rev=write("revise",cmd(revised,null));
            var edited=write("save-draft",cmd(rev,form(1L,"2026-12-05","DTS","DTS","DTS","REPORT")));
            assertEquals(5L,query.details(filter).getTotal());
            assertThrows(RuntimeException.class,()->write("confirm",cmd(rev,null)));
            var v2=write("confirm",cmd(edited,null));
            assertEquals(a.reportNo(),v2.reportNo());
            assertEquals(1L,query.details(filter).getTotal());
            assertEquals(1,service.detail(a.reviewId(),a.versionId(),null).version().number());
            assertFalse(service.history(a.reviewId(),1,20).isEmpty());
            assertFalse(service.diff(a.reviewId(),v2.versionId(),null).isEmpty());
            doReturn(4L).when(access).actor();
            assertEquals(0L,query.details(filter).getTotal());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.read(a.reviewId(),false));
            doReturn(1L).when(access).actor();
            doReturn(2L).when(access).tenant();
            assertEquals(0L,query.reviews(filter).getTotal());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.detail(a.reviewId(),a.versionId(),null));
            doReturn(1L).when(access).tenant();
            doReturn(true).when(access).all("review");
            assertEquals(1L,query.details(filter).getTotal());
            assertEquals("免疫",service.detail(a.reviewId(),a.versionId(),null).version().snapshot().platformName());
            write("void",cmd(v2,null));
            assertThrows(RuntimeException.class,()->write("revise",cmd(v2,null)));
            assertThrows(RuntimeException.class,()->tx.execute(s->{
                numbers.issueScopedByCode("QC_REVIEW_REPORT","7","24BAS0007/QC/P",123L);
                throw new IllegalStateException("rollback");
            }));
            assertEquals("24BAS0007/QC/P001",create(form(7L,"2026-12-02")).reportNo());
            for(int last:List.of(9,99,999)) {
                db.update("UPDATE infra_number_scope SET last_no=? WHERE scope_key='7' AND tenant_id=1",last);
                if(last==999) assertThrows(RuntimeException.class,()->create(form(7L,"2026-12-02")));
                else assertEquals("24BAS0007/QC/P"+String.format("%03d",last+1),create(form(7L,"2026-12-02")).reportNo());
            }
            var other=form(2L,"2026-11-14","OTHER");
            var wrong=new ReviewForm(other.projectId(),"IMMUNE",1L,2L,other.reviewDate(),other.sentDate(),other.dueDate(),
                    false,"迟交",true,null,false,"页数不同",true,other.items(),other.findings(),other.response());
            var second=create(wrong);
            assertEquals("24BAS0002/QC/P002",second.reportNo());
            when(projects.search("0002",1,30)).thenReturn(new cn.iocoder.yudao.framework.common.pojo.PageResult<>(
                    List.of(new ReagentItemApi.Item(2L,"24BAS0002",1,"","",0)),1L));
            assertEquals(List.of(Map.of("projectId",2L,"platformCode","IMMUNE")),service.options("0002",1,30).get("defaults"));
            var byProject=new QualityQuery.Filter();
            byProject.projectId=2L;
            byProject.startDate=filter.startDate;
            byProject.endDate=filter.endDate;
            assertEquals(2,((List<?>)query.summary(byProject).get("groups")).size());
            byProject.kind="PROJECT";
            assertEquals(1L,query.details(byProject).getTotal());
            assertTrue(query.details(byProject).getList().get(0).get("platformName").toString().contains("、"));
            byProject.platformCode="FLOW";
            assertEquals(1L,query.reviews(byProject).getTotal());
            var current=service.detail(second.reviewId(),null,null).version().snapshot().form();
            var changed=new ReviewForm(current.projectId(),"FLOW",current.sdUserId(),current.qcUserId(),current.reviewDate(),
                    current.sentDate(),current.dueDate(),current.submittedOnTime(),current.submitReason(),current.reviewedOnTime(),
                    current.reviewReason(),current.pagesMatch(),current.pagesReason(),true,current.items(),current.findings(),current.response());
            var editedPlatform=write("update-confirmed",cmd(second,changed));
            assertEquals(second.reportNo(),editedPlatform.reportNo());
            assertEquals("统计平台",service.diff(second.reviewId(),editedPlatform.versionId(),null).get(0).field());
            assertEquals("免疫",service.detail(second.reviewId(),second.versionId(),null).version().snapshot().platformName());
            assertEquals(2L,query.reviews(byProject).getTotal());
            assertEquals(List.of(Map.of("projectId",2L,"platformCode","FLOW")),service.options("0002",1,30).get("defaults"));
            var third=create(wrong);
            write("void",cmd(third,null));
            assertEquals(List.of(Map.of("projectId",2L,"platformCode","FLOW")),service.options("0002",1,30).get("defaults"));
            var pending=form(9L,"2026-11-03","DTS","DTS")
                    .withResponse(new Response(true,List.of(5L,6L),null,false,null,null,null,null));
            var firstKey=pending.findings().get(0).findingKey();
            var secondKey=pending.findings().get(1).findingKey();
            var noPeople=pending.withResponse(new Response(true,List.of(),"",false,null,null,null,null));
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noPeople)));
            var noDate=new ReviewForm(9L,"IMMUNE",1L,2L,"2026-11-03","2026-11-03",null,null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),pending.response());
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noDate)));
            var assigned=create(pending);
            var inbox=new QualityQuery.Filter();
            inbox.replyStatus="待回复";
            assertEquals(0,query.replies(inbox).getTotal());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.replyDetail(assigned.reviewId()));
            doReturn(5L).when(access).actor();
            assertEquals(1,query.replies(inbox).getTotal());
            var prefilled=service.replyDetail(assigned.reviewId()).version().snapshot().form();
            assertFalse(prefilled.response().submitted());
            assertEquals("已核对原始记录，完成更正。",prefilled.findings().get(0).reply());
            assertNull(prefilled.findings().get(1).reply());
            for(var invalid:List.of(
                    List.of(new FindingReply(firstKey,"重复"),new FindingReply(firstKey,"重复")),
                    List.of(new FindingReply(UUID.randomUUID(),"其他发现"),new FindingReply(secondKey,"回复")),
                    List.of(new FindingReply(firstKey," "),new FindingReply(secondKey,null)))) {
                assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(new Answer(assigned.reviewId(),assigned.lockVersion(),invalid))));
            }
            var answer=new Answer(assigned.reviewId(),assigned.lockVersion(),List.of(
                    new FindingReply(secondKey,"补齐日期"),new FindingReply(firstKey,"已核对签字")));

            var done=tx.execute(st->service.answer(answer));
            assertEquals(assigned.reportNo(),done.reportNo());
            assertEquals(0,query.replies(inbox).getTotal());
            doReturn(6L).when(access).actor();
            assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(answer)));
            var answered=service.replyDetail(assigned.reviewId()).version().snapshot();
            assertEquals(5L,answered.form().response().authorId());
            assertEquals("已核对签字",answered.form().findings().get(0).reply());
            assertEquals("补齐日期",answered.form().findings().get(1).reply());
            var doc=new QualityReviewWordRenderer().render("v6",answered,assigned.reportNo());
            sample("answered.docx",doc);
            try(var zip=new ZipInputStream(new ByteArrayInputStream(doc))) {
                for(ZipEntry e;(e=zip.getNextEntry())!=null;) if("word/document.xml".equals(e.getName())) {
                    String xml=new String(zip.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                    assertEquals(2,xml.split("Response",-1).length-1);
                    assertTrue(xml.indexOf("已核对签字")>xml.indexOf("1．发现") && xml.indexOf("已核对签字")<xml.indexOf("2．发现"));
                    assertTrue(xml.indexOf("补齐日期")>xml.indexOf("2．发现"));
                }
            }
            doReturn(1L).when(access).actor();
            filter.projectId=9L;
            filter.mode="FULL";
            filter.groupBy="PLATFORM_PROJECT";
            var bytes=new QualityStatisticsExcelExporter(query,access).export(filter);
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                assertEquals("已核对签字",wb.getSheet("统计").getRow(3).getCell(8).getStringCellValue());
                assertEquals("补齐日期",wb.getSheet("统计").getRow(4).getCell(8).getStringCellValue());
                assertEquals("补齐日期",wb.getSheet("发现项明细").getRow(3).getCell(6).getStringCellValue());
                assertFalse(wb.getSheet("统计").getMergedRegions().stream().anyMatch(r->"I4:I5".equals(r.formatAsString())));
                assertEquals("已回复",wb.getSheet("审核清单").getRow(2).getCell(19).getStringCellValue());
            }
            // Old clients cannot mark a report answered on behalf of the assignee.
            var forged=pending.withResponse(new Response(true,List.of(5L),null,true,null,9L,"假姓名","假时间"));
            var created=create(forged);
            var actual=service.detail(created.reviewId(),null,null).version().snapshot().form().response();
            assertFalse(actual.submitted());
            assertNull(actual.authorId());
            assertNull(actual.answeredAt());
            doReturn(5L).when(access).actor();
            var allReplies=new QualityQuery.Filter();
            assertEquals(List.of("待回复","已回复"),query.replies(allReplies).getList().stream()
                    .map(row->row.get("replyStatus")).toList());
            assertEquals(1,query.replies(inbox).getTotal());
            allReplies.pageSize=1;
            allReplies.pageNo=2;
            assertEquals(done.reviewId(),query.replies(allReplies).getList().get(0).get("reviewId"));
            allReplies.pageNo=1;
            allReplies.replyStatus="已回复";
            assertEquals(1,query.replies(allReplies).getTotal());
            doReturn(1L).when(access).actor();
            var reassigned=answered.form().withResponse(new Response(true,List.of(5L),null,false,null,null,null,null));
            var retained=write("update-confirmed",cmd(done,reassigned));
            var preserved=service.detail(done.reviewId(),null,null).version().snapshot().form().response();
            assertTrue(preserved.submitted());
            assertEquals(5L,preserved.authorId());
            assertEquals(answered.form().response().answeredAt(),preserved.answeredAt());
            write("update-confirmed",cmd(retained,reassigned.withFindings(pending.findings())));
            var reopened=service.detail(done.reviewId(),null,null).version().snapshot().form().response();
            assertFalse(reopened.submitted());
            assertNull(reopened.authorId());
            var noReply=new ReviewForm(9L,"IMMUNE",1L,2L,"2026-11-11","2026-11-11","2026-11-18",null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),new Response(false,List.of(),null,false,null,null,null,null));
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noDate.withResponse(noReply.response()))));
            var cleanWithoutDate=new ReviewForm(9L,"IMMUNE",1L,2L,"2026-11-03","2026-11-03",null,null,null,
                    null,null,null,null,false,pending.items(),List.of(),null);
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,cleanWithoutDate)));
            var exempt=create(noReply);
            var exemptForm=service.detail(exempt.reviewId(),null,null).version().snapshot().form();
            assertFalse(exemptForm.response().required());
            assertFalse(exemptForm.response().submitted());
            assertTrue(exemptForm.response().userIds().isEmpty());
            assertEquals("2026-11-18",exemptForm.dueDate());
            assertEquals(pending.repliesByKey(),exemptForm.repliesByKey());
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.replyDetail(exempt.reviewId()));
            assertThrows(RuntimeException.class,()->create(noReply.withResponse(new Response(true,List.of(),"",false,null,null,null,null))));
            assertEquals(1L,((Map<?,?>)query.summary(filter).get("totals")).get("exemptCount"));
            var pool=Executors.newFixedThreadPool(2);
            try {
                var race=create(pending);
                var actor=new ThreadLocal<Long>();
                doAnswer(call->actor.get()==null?1L:actor.get()).when(access).actor();
                var barrier=new CyclicBarrier(2);
                List<Callable<Boolean>> attempts=new ArrayList<>();
                for(long id:List.of(5L,6L)) attempts.add(()->{
                    TenantContextHolder.setTenantId(1L);
                    actor.set(id);
                    try {
                        barrier.await(10,TimeUnit.SECONDS);
                        tx.execute(st->service.answer(new Answer(race.reviewId(),race.lockVersion(),List.of(new FindingReply(firstKey,"回复人 "+id),new FindingReply(secondKey,"")))));
                        return true;
                    } catch (RuntimeException ex) {
                        assertTrue(ex.getMessage().contains("已更新"),ex.toString());
                        return false;
                    } finally {actor.remove();TenantContextHolder.clear();}
                });
                var replies=pool.invokeAll(attempts);
                assertNotEquals(replies.get(0).get(),replies.get(1).get());
                assertEquals(2,service.detail(race.reviewId(),null,null).version().number());
                Callable<String> task=()->{
                    TenantContextHolder.setTenantId(1L);
                    try {return create(form(3L,"2026-11-01")).reportNo();}
                    finally {TenantContextHolder.clear();}
                };
                var jobs=pool.invokeAll(List.of(task,task));
                assertEquals(Set.of("24BAS0003/QC/P001","24BAS0003/QC/P002"),Set.of(jobs.get(0).get(),jobs.get(1).get()));
            } finally {pool.shutdownNow();}
        } finally {TenantContextHolder.clear();}
    }
}
