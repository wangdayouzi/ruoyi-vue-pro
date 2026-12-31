package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.biz.system.dict.dto.DictDataRespDTO;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.quality.controller.admin.review.QualityReviewController;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.QualityArchiveReqVO;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.statistics.QualityStatisticsController;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO;
import cn.iocoder.yudao.module.quality.controller.admin.vo.QualityQueryReqVO.AnswerFilter;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityEventMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityProjectMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityQueryMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityRequestMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityReviewMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityTemplateMapper;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityVersionMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.*;
import cn.iocoder.yudao.module.quality.service.review.*;
import cn.iocoder.yudao.module.quality.service.review.QualityOpeningService.Request;
import cn.iocoder.yudao.module.quality.service.statistics.QualityQuery;
import cn.iocoder.yudao.module.system.api.dict.DictDataApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityFlowTest {
    private static final String ON_TIME_DUE = ReviewForm.today().plusDays(10).isAfter(LocalDate.of(2026, 12, 31))
            ? ReviewForm.today().plusDays(10).toString() : "2026-12-31";
    private static ReviewForm form(Long project,String day,String... types) {
        var items=new ArrayList<Item>();
        var findings=new ArrayList<Finding>();
        boolean folder=project==2L;
        for(String type:folder ? List.of("FOLDER"):types.length==0 ? List.of("DTS"):List.of("DTS","DTS","REPORT"))
            items.add(new Item(UUID.randomUUID(),type,type.equals("FOLDER")?"研究记录本第 2 册":"分析批 "+(items.size()+1)));
        for(String type:types) findings.add(new Finding(UUID.randomUUID(),
                items.stream().filter(x->x.itemType().equals(type) || folder).findFirst().orElseThrow().itemKey(),
                type,"发现 "+(findings.size()+1)+"：时间记录有误 & <检查>"));
        return new ReviewForm("24BAS000" + project,folder?"FLOW":"IMMUNE",1L,2L,day,day,ON_TIME_DUE,
                folder?false:null,folder?"补交记录":null,folder?true:null,null,folder?false:null,folder?"缺第 6 页":null,
                !findings.isEmpty(),items,findings,
                findings.isEmpty()?null:new Response(true,List.of(1L),null,false,null,null,null,null));
    }

    private static void sample(String file,byte[] bytes) throws IOException {
        if(System.getenv("QC_TEST_OUTPUT")!=null) Files.write(Path.of(System.getenv("QC_TEST_OUTPUT"),file),bytes);
    }

    private static void placeholderSample(String file, Snapshot snapshot, String number) throws Exception {
        var renderer = new QualityReviewWordRenderer();
        for (String version : List.of("tpl1", "tpl1-sh")) {
            var bytes = renderer.render(version, snapshot, number);
            sample(version + "-" + file, bytes);
            checkPlaceholderReport(bytes, snapshot, number);
        }
    }

    private static void checkPlaceholderReport(byte[] bytes, Snapshot snapshot, String number) throws Exception {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                if (!"word/document.xml".equals(e.getName())) continue;
                String text = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder()
                        .parse(zip).getDocumentElement().getTextContent();
                assertFalse(text.contains("{{"));
                assertTrue(text.contains(number) && text.contains(snapshot.form().dueDate()));
                int position = 0;
                for (var finding : snapshot.form().findings()) {
                    int issue = text.indexOf(finding.description(), position);
                    assertTrue(issue >= position);
                    position = issue + finding.description().length();
                    if (finding.answered()) {
                        int reply = text.indexOf(finding.reply(), position);
                        assertTrue(reply >= position);
                        position = reply + finding.reply().length();
                    }
                }
                return;
            }
            fail("Word 缺少正文");
        }
    }

    @Test void wordBranches() throws Exception {
        for(boolean yes:List.of(true,false)) {
            var f=yes?form(2L,"2026-11-05","OTHER","OTHER"):form(1L,"2026-11-05");
            f.validate();
            if (yes) {
                var first=f.findings().get(0);
                f.findings().set(0,new Finding(first.findingKey(),first.itemKey(),first.findingType(),first.description(),
                        "已核对原始记录，完成更正。",5L,"项目组","2026-11-06 10:00:00"));
            }
            var snapshot = new Snapshot(f, "流式","测试负责人","测试审查员");
            placeholderSample(yes ? "findings.docx" : "none.docx", snapshot, "24BAS0001-QC-P001");
            var bytes=new QualityReviewWordRenderer().render("v6",snapshot,"24BAS0001-QC-P001");
            sample(yes?"findings.docx":"none.docx",bytes);
            try(var z=new ZipInputStream(new ByteArrayInputStream(bytes))) {
                String xml="";
                for(ZipEntry e;(e=z.getNextEntry())!=null;) if(e.getName().equals("word/document.xml"))
                    xml=new String(z.readAllBytes(),StandardCharsets.UTF_8);
                assertTrue(xml.contains("☑"));
                assertTrue(xml.contains(f.dueDate()));
                assertTrue(xml.contains("24BAS0001-QC-P001") && xml.contains("Signature"));
                assertEquals(yes,xml.contains("缺第 6 页"));
                assertEquals(yes,xml.contains("2．发现 2"));
                assertEquals(yes?2:0,xml.split("Response",-1).length-1);
                if(yes) assertTrue(xml.indexOf("已核对原始记录")>xml.indexOf("1．发现 1")
                        && xml.indexOf("已核对原始记录")<xml.indexOf("2．发现 2"));
                assertFalse(xml.contains("若无发现项"));
            }
        }
    }
    @Test void rejectUnknownTemplateAndUnauthorizedReplies() {
        var original=form(1L,"2026-11-05","DTS","DTS");
        var snap=new Snapshot(original, "免疫","负责人","检查员");
        assertThrows(RuntimeException.class,()->new QualityReviewWordRenderer().render("v7",snap,"24BAS0001-QC-P001"));
        var first=original.findings().get(0);
        var forged=new Finding(first.findingKey(),first.itemKey(),first.findingType(),first.description(),
                "代填",5L,"伪造签名","2026-11-06 10:00:00");
        assertThrows(RuntimeException.class,()->original.withFindings(List.of(forged)).validate());
        assertThrows(RuntimeException.class,()->original.withResponse(
                new Response(false,List.of(),null,false,null,null,null,null)).validate());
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

    @Test void rejectInvalidDatesAndNonPrintableInputBeforeIssuing() {
        for (String date : List.of("2026-02-29", "2026-13-01", "0000-01-01", "2026-1-1")) {
            assertThrows(ServiceException.class, () -> form(1L, date).validate());
        }
        for (String text : List.of("\u00a0", "不可打印\u000b内容", "控制\u0000符", "字".repeat(32768))) {
            var f = form(1L, "2026-11-05", "DTS");
            var line = f.findings().get(0);
            var invalid = new Finding(line.findingKey(), line.itemKey(), line.findingType(), text);
            assertThrows(ServiceException.class, () -> f.withFindings(List.of(invalid)).validate());
        }
        ReviewForm.checkDocumentText("项目 1\n中文 & <表格>\t核对", "回复");
    }

    @Test void historicalDetailUsesItsOwnDateEvenWhenWebDatesDefaultToTimestamps() throws Exception {
        var form = form(1L, "2026-11-05", "DTS");
        var snapshot = new Snapshot(form, "免疫", "SD", "QC");
        var report = new QualityReviewService.Review(1,2,"A", "A-QC-P001", "CONFIRMED", 8L, 2);
        LocalDate afterDue = LocalDate.parse(form.dueDate()).plusDays(1);
        var version = new QualityReviewService.Version(7, 1, null, 2, "SUPERSEDED", "tpl3", snapshot, afterDue);
        var detail = new QualityReviewService.Detail(report, version);
        assertTrue(detail.getFindingTimings().get(form.findings().get(0).findingKey()).overdue());
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .enable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        assertEquals(afterDue.toString(), json.readTree(json.writeValueAsBytes(detail)).at("/version/frozenOn").asText());
    }

    @Test void downloadMustRecheckStatusAfterConversion() throws Exception {
        var reviews = mock(QualityReviewService.class);
        var files = mock(QualityReportFiles.class);
        var access = mock(QualityAccess.class);
        var controller = new QualityReviewController(reviews, null, files, access);
        var snapshot = new Snapshot(form(1L, "2026-11-05"), "免疫", "SD", "QC");
        var report = new QualityReviewService.Review(1,2,"A", "A-QC-P001", "CONFIRMED", 7L, 1);
        var version = new QualityReviewService.Version(7, 1, null, 2, "EFFECTIVE", "v6", snapshot);
        var detail = new QualityReviewService.Detail(report, version);
        when(reviews.detail(1,null,null)).thenReturn(detail);
        when(reviews.detail(1,7L,null)).thenReturn(detail);
        when(files.get(any(),eq(true))).thenReturn("%PDF-test".getBytes(StandardCharsets.US_ASCII));
        when(reviews.read(1,false)).thenReturn(
                new QualityReviewService.Review(1,2,"A",report.reportNo(),"CONFIRMED",8L,2),
                new QualityReviewService.Review(1,2,"A",report.reportNo(),"VOID",7L,2));
        assertThrows(ServiceException.class, () -> controller.download(1,null,1,"pdf", report.reportNo()));
        assertThrows(ServiceException.class, () -> controller.download(1,7L,1,"pdf", report.reportNo()));
        verify(access,never()).log(anyString(),any(),any(),any(),anyString());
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
    QualityReportFiles reportFiles;
    QualityAccess access;
    TransactionTemplate tx;
    private Result write(String action,Command c) {
        return tx.execute(status->service.write(action,c));
    }
    private Command cmd(Result r,ReviewForm f) {
        return new Command(UUID.randomUUID(),r==null?null:r.reviewId(),r==null?null:r.draftId(),
                r==null?null:r.lockVersion(),r==null?null:r.versionId(),"测试修改",f);
    }
    private long insertLegacyRevision(Result report) {
        return db.queryForObject("""
                INSERT INTO quality_review_version (tenant_id, review_id, previous_version_id, editor_user_id, data)
                SELECT tenant_id, review_id, id, 1, data FROM quality_review_version
                WHERE tenant_id = 1 AND review_id = ? AND id = ? AND status = 'EFFECTIVE'
                RETURNING id
                """, Long.class, report.reviewId(), report.versionId());
    }

    private void verifyDirectEditOnly(QualityQuery query, Result report, QualityQueryReqVO drafts, ReviewForm changed) {
        // 即使尚未执行清理脚本，旧修改稿也不应占用正式报告或成为可操作的初稿。
        long obsolete = insertLegacyRevision(report);
        assertEquals(0L, query.reviews(drafts).getTotal());
        var reports = query.reviews(new QualityQueryReqVO());
        assertEquals(3L, reports.getTotal());
        var row = reports.getList().stream().filter(r -> report.reviewId().equals(r.get("reviewId")))
                .findFirst().orElseThrow();
        assertEquals(report.versionId(), row.get("versionId"));
        assertNull(row.get("draftId"));
        assertNull(row.get("editorId"));
        var actions = (Set<?>) row.get("allowedActions");
        assertTrue(actions.containsAll(Set.of("revise", "void", "remind", "adjust-overdue")));
        assertFalse(actions.contains("discard"));
        assertThrows(ServiceException.class, () -> service.detail(report.reviewId(), null, obsolete));
        assertThrows(ServiceException.class, () -> service.detail(report.reviewId(), obsolete, null));
        assertThrows(ServiceException.class, () -> write("revise", cmd(report, null)));
        for (String action : List.of("save-draft", "confirm", "discard-draft", "update-confirmed")) {
            var oldRequest = new Command(UUID.randomUUID(), report.reviewId(), obsolete, report.lockVersion(),
                    action.equals("update-confirmed") ? report.versionId() : null, "旧客户端", changed);
            assertThrows(ServiceException.class, () -> write(action, oldRequest));
        }
        doReturn(false).when(access).can("review:revise");
        assertThrows(AccessDeniedException.class, () -> write("update-confirmed", cmd(report, changed)));
        doReturn(true).when(access).can("review:revise");
    }

    private Result create(ReviewForm f) {
        var saved=write("save-draft",cmd(null,f));
        var confirm=cmd(saved,null);
        var result=write("confirm",confirm);
        assertEquals(result,write("confirm",confirm));
        return result;
    }

    private static DictDataRespDTO platform(String value, String label, int status) {
        var option = new DictDataRespDTO();
        option.setValue(value);
        option.setLabel(label);
        option.setStatus(status);
        return option;
    }

    private static DictDataApi platformDictionaries() {
        var dictionaries = mock(DictDataApi.class);
        when(dictionaries.getDictDataList("quality_platform_sh")).thenReturn(List.of(
                platform("FLOW", "流式", 0), platform("IMMUNE", "免疫", 0),
                platform("OFF", "已停用", 1), platform("CELL", "细胞", 0), platform("GENE", "基因", 0)));
        when(dictionaries.getDictDataList("quality_platform_nb")).thenReturn(List.of(
                platform("IMMUNE", "免疫", 0), platform("MASS_SPEC", "质谱", 0), platform("BIOCHEM", "生化", 0)));
        return dictionaries;
    }

    @Test void platformsFollowCurrentTenantAndQueryPermission() {
        var guard = spy(new QualityAccess(null, null, null));
        var reviews = new QualityReviewService(null, null, null, null, guard, null, null, null, null, null,
                platformDictionaries(), null, null);
        doReturn(false).when(guard).can(anyString());
        assertThrows(AccessDeniedException.class, reviews::platformOptions);
        doReturn(true).when(guard).can("statistics:query");
        doReturn(124L).when(guard).tenant();
        assertEquals(List.of("免疫", "质谱", "生化"),
                reviews.platformOptions().stream().map(QualityReviewService.Platform::label).toList());
        doReturn(true).when(guard).can("review:query");
        doReturn(false).when(guard).can("statistics:query");
        doReturn(123L).when(guard).tenant();
        assertEquals(List.of("流式", "免疫", "细胞", "基因"),
                reviews.platformOptions().stream().map(QualityReviewService.Platform::label).toList());
    }

    @Test void archiveNamesArePortableAndVersioned() {
        var path=QualityReportPath.of("SH26BAS0001-QC-P026",3,"2027-01-02","质谱");
        assertEquals(List.of("2027年","质谱","SH26BAS0001"),path.directory());
        assertEquals("SH26BAS0001-QC-P026-V3",path.filename());
        var clean = QualityReportPath.of("text-QC-P001", 4, "2026-12-28", "免疫");
        assertEquals(List.of("2026年", "免疫", "text"), clean.directory());
        assertEquals("text-QC-P001-V4", clean.filename());
        assertEquals(clean, QualityReportPath.of("text /QC/P001", 4, "2026-12-28", "免疫"));
        assertEquals("NB-test-QC-P004-V1", QualityReportPath.of("NB-test-QC-P004", 1,
                "2026-12-28", "免疫").filename());
        Set<String> projects=new HashSet<>();
        for (String project:List.of("../A","..\\A","..","CON","A*B","A:B","中文".repeat(42))) {
            var safe=QualityReportPath.of(project+"-QC-P001",1,"2026-12-31","生化");
            String part=safe.directory().get(2);
            assertTrue(projects.add(part));
            assertNotEquals("..",part);
            assertNotEquals("CON",part);
            assertFalse(part.contains("/") || part.contains("\\") || part.contains(":") || part.endsWith("."));
            assertTrue((safe.filename()+".docx").getBytes(StandardCharsets.UTF_8).length<=255);
        }
    }

    @Test void rollbackDoesNotQueueFilesAndIncompleteVersionsAreLazy() {
        var renderer=mock(QualityReviewWordRenderer.class);
        var converter=mock(OfficeConverter.class);
        var storage=mock(QualityFileStorage.class);
        var files=new QualityReportFiles(storage,renderer,converter,mock(QualityTemplateService.class));
        TransactionSynchronizationManager.initSynchronization();
        try {
            var open=new Snapshot(form(1L,"2026-11-01","DTS"), "免疫","张","李");
            files.prepareAfterCommit(new QualityReportFiles.Source(1,1,1,"24BAS0001-QC-P001","v6",open));
            assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
            var ready=new Snapshot(form(1L,"2026-11-01"), "免疫","张","李");
            files.prepareAfterCommit(new QualityReportFiles.Source(1,2,1,"24BAS0001-QC-P002","v6",ready));
            var callbacks=TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1,callbacks.size());
            callbacks.get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verifyNoInteractions(renderer,converter,storage);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            files.shutdown();
        }
    }

    @Test
    void shutdownAllowsCurrentReportToFinishBeforeClosingItsIndex() throws Exception {
        var renderer = mock(QualityReviewWordRenderer.class);
        var converter = mock(OfficeConverter.class);
        var service = new QualityReportFiles(mock(QualityFileStorage.class), renderer, converter,
                mock(QualityTemplateService.class));
        var rendering = new CountDownLatch(1);
        byte[] word = {1, 2, 3};
        when(renderer.render(anyString(), any(), anyString())).thenAnswer(invocation -> {
            rendering.countDown();
            // 模拟正在渲染的请求。立即中断会导致后续索引写入和 PDF 转换都被跳过。
            Thread.sleep(150);
            return word;
        });
        when(converter.toPdf(word, "docx")).thenReturn("%PDF-test".getBytes(StandardCharsets.US_ASCII));
        TransactionSynchronizationManager.initSynchronization();
        try {
            var ready = new Snapshot(form(1L, "2026-11-01"), "免疫", "张", "李");
            service.prepareAfterCommit(new QualityReportFiles.Source(1, 1, 1, "24BAS0001-QC-P001", "v6", ready));
            TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
            assertTrue(rendering.await(3, TimeUnit.SECONDS));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            service.shutdown();
        }
        verify(converter).toPdf(word, "docx");
    }

    // 仅在为租户 1 开通了 QC 的一次性本地测试库执行。
    @Test @EnabledIfEnvironmentVariable(named="QC_TEST_URL",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void postgresFlow(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("QC_TEST_URL"),"postgres","");
        db=new JdbcTemplate(ds);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM quality_review",Integer.class),
                "QC_TEST_URL must point to an empty, disposable QC test database");
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        TenantContextHolder.setTenantId(1L);
        var session = QualityTestMappers.create(ds);
        var eventMapper = session.getMapper(QualityEventMapper.class);
        access = spy(new QualityAccess(null, null, eventMapper));
        doReturn(1L).when(access).actor();
        doReturn(true).when(access).can(anyString());
        doReturn(false).when(access).all(anyString());
        var projects = new QualityProjectService(access, session.getMapper(QualityProjectMapper.class));
        var user=mock(AdminUserApi.class);
        when(user.getUser(anyLong())).thenAnswer(inv -> {
            var u=new AdminUserRespDTO();
            u.setId(inv.getArgument(0));
            u.setNickname("模拟人员"+inv.getArgument(0));u.setStatus(0);
            return u;
        });
        when(user.getUserMap(anyCollection())).thenAnswer(inv -> {
            Map<Long,AdminUserRespDTO> people = new HashMap<>();
            for (Long id : inv.<Collection<Long>>getArgument(0)) people.put(id,user.getUser(id));
            return people;
        });
        var numbers = QualityTestMappers.numbers(session, access);
        var converter=mock(OfficeConverter.class);
        when(converter.toPdf(any(byte[].class),eq("docx"))).thenReturn("%PDF-test".getBytes());
        var renderer=spy(new QualityReviewWordRenderer());
        var publisher = mock(ApplicationEventPublisher.class);
        var templates = new QualityTemplateService(session.getMapper(QualityTemplateMapper.class), access, renderer);
        reportFiles = new QualityReportFiles(new QualityFileStorage(session.getMapper(QualityFileMapper.class),
                root.toString()), renderer, converter, templates);
        var files = reportFiles;
        var responders = mock(QualityResponderService.class);
        when(responders.eligibleIds(anyCollection())).thenAnswer(i -> Set.copyOf(i.<Collection<Long>>getArgument(0)));
        service = new QualityReviewService(session.getMapper(QualityReviewMapper.class),
                session.getMapper(QualityVersionMapper.class), session.getMapper(QualityRequestMapper.class),
                eventMapper, access, projects, user, numbers, files, publisher, platformDictionaries(), templates, responders);
        var query=new QualityQuery(access, session.getMapper(QualityQueryMapper.class));
        var reviewApi=new QualityReviewController(service,query,files,access);
        var filter=new QualityQueryReqVO();
        filter.setStartDate(LocalDate.parse("2026-11-01"));filter.setEndDate(LocalDate.parse("2026-11-30"));
        try {
            var opening = new QualityOpeningService(access, numbers, session.getMapper(QualityReviewMapper.class),
                    session.getMapper(QualityFileMapper.class));
            verifyTenantIsolation(query, reviewApi, publisher, opening, projects, templates);
            clearInvocations(renderer, converter);
            TenantContextHolder.setTenantId(124L);
            var base = form(2L,"2026-11-05");
            var invalidPlatform = assertThrows(RuntimeException.class, () -> write("save-draft",cmd(null,base)));
            assertTrue(invalidPlatform.getMessage().contains("当前租户可用的统计平台"));
            for (var platform : service.platformOptions()) {
                var form = new ReviewForm(base.baseId(),platform.value(),base.sdUserId(),base.qcUserId(),
                        base.reviewDate(),base.sentDate(),base.dueDate(),base.submittedOnTime(),base.submitReason(),
                        base.reviewedOnTime(),base.reviewReason(),base.pagesMatch(),base.pagesReason(),
                        base.hasFinding(),base.items(),base.findings(),base.response());
                var draft = write("save-draft",cmd(null,form));
                assertEquals(platform.label(),service.detail(draft.reviewId(),null,draft.draftId()).version().snapshot().platformName());
                write("discard-draft",cmd(draft,null));
            }
            TenantContextHolder.setTenantId(1L);
            var duplicate=write("save-draft",cmd(null,form(1L,"2026-11-05")));
            var drafts = new QualityQueryReqVO().setMineDraft(true);
            var initialDraft = query.reviews(drafts);
            assertEquals(1L, initialDraft.getTotal());
            assertEquals(duplicate.draftId(), initialDraft.getList().get(0).get("versionId"));
            assertEquals(duplicate.draftId(), initialDraft.getList().get(0).get("draftId"));
            write("discard-draft",cmd(duplicate,null));
            verifyNoInteractions(publisher);
            var a=create(form(1L,"2026-11-05","DTS","DTS","DTS","REPORT"));
            assertEquals("24BAS0001-QC-P001",a.reportNo());
            var readyForm = form(1L,"2026-11-06");
            var ready=create(readyForm);
            assertEquals("24BAS0001-QC-P002",ready.reportNo());
            // create 会用同一个 requestId 重试确认。两种报告均只发一次。
            verify(publisher).publishEvent(new QualityNoFindingNoticeEvent(1L, ready.reviewId(), "24BAS0001",
                    ready.reportNo(), 1L, "模拟人员2", "2026-11-06", readyForm.items()));
            verify(publisher).publishEvent(new QualityReplyReminderEvent(
                    1L, a.reviewId(), "24BAS0001", a.reportNo(), ON_TIME_DUE, 4, List.of(1L)));
            verifyNoMoreInteractions(publisher);
            assertEquals("24BAS0002-QC-P001",create(form(2L,"2026-11-07","OTHER")).reportNo());
            assertEquals(3L,query.reviews(filter).getTotal());
            var ascending = new QualityQueryReqVO().setSentDateAsc(true);
            ascending.setPageSize(1);
            assertEquals(a.reviewId(), query.reviews(ascending).getList().get(0).get("reviewId"));
            ascending.setPageNo(2);
            assertEquals(ready.reviewId(), query.reviews(ascending).getList().get(0).get("reviewId"));
            assertEquals(5L,query.details(filter).getTotal());
            verifyStatisticsAndPaging(query, filter);
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                assertEquals(1, db.update("""
                        UPDATE quality_finding SET item_id = NULL
                        WHERE tenant_id = 1 AND version_id = ? AND finding_no = 1
                        """, a.versionId()));
                var details = query.details(filter);
                assertEquals(5L, details.getTotal());
                assertEquals(5, details.getList().size());
                assertEquals(5, query.exportData(filter).findings().size());
            });
            var out=new QualityStatisticsExcelExporter(query,access).export(filter);
            sample("quality.xlsx",out);
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(out))) {
                assertEquals(4,wb.getNumberOfSheets());
                var monthly=wb.getSheetAt(0);
                assertEquals("统计",monthly.getSheetName());
                monthly.validateMergedRegions();
                assertEquals("2026年11月 质量指标相关数据统计",monthly.getRow(0).getCell(1).getStringCellValue());
                assertEquals("报告数量",monthly.getRow(1).getCell(4).getStringCellValue());
                assertEquals(2,monthly.getRow(3).getCell(4).getNumericCellValue());
                assertTrue(monthly.getMergedRegions().stream().anyMatch(r->r.formatAsString().equals("E4:E6")));
                assertEquals(3,monthly.getRow(3).getCell(3).getNumericCellValue());
                assertEquals("",monthly.getRow(3).getCell(8).getStringCellValue());
                assertEquals("",monthly.getRow(4).getCell(8).getStringCellValue());
                assertTrue(monthly.getMergedRegions().stream().anyMatch(r->r.formatAsString().equals("G4:G6")));
                assertEquals("仪器",monthly.getRow(monthly.getLastRowNum()).getCell(0).getStringCellValue());
                var total=wb.getSheet("质量指标汇总").getRow(2);
                int[] expected={3,2,1,5,2,2,1,3,1,1,1,1,1,1};
                for(int j=0;j<expected.length;j++) assertEquals(expected[j],total.getCell(j+1).getNumericCellValue());
                assertEquals(7,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
                assertEquals(5,wb.getSheet("审核清单").getPhysicalNumberOfRows());
            }
            checkArchive(root, query, reviewApi, ready, a, renderer, converter);
            clearInvocations(converter);
            var api=MockMvcBuilders.standaloneSetup(
                    reviewApi,
                    new QualityStatisticsController(
                            query,new QualityStatisticsExcelExporter(query,access))).build();
            for (String route : List.of("/quality/review/page", "/quality/review/reply-page", "/quality/statistics/details")) {
                api.perform(MockMvcRequestBuilders.get(route).param("pageNo", "0"))
                        .andExpect(MockMvcResultMatchers.status().isBadRequest());
                api.perform(MockMvcRequestBuilders.get(route).param("pageSize", "-1"))
                        .andExpect(MockMvcResultMatchers.status().isBadRequest());
                api.perform(MockMvcRequestBuilders.get(route).param("pageSize", "101"))
                        .andExpect(MockMvcResultMatchers.status().isBadRequest());
            }
            var mvc=MockMvcRequestBuilders
                    .get("/quality/statistics/summary").param("startDate","2026-11-01").param("endDate","2026-11-30");
            TenantContextHolder.setTenantId(124L);
            api.perform(MockMvcRequestBuilders.get("/quality/review/platform-options"))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data[1].value").value("MASS_SPEC"))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data[2].value").value("BIOCHEM"));
            TenantContextHolder.setTenantId(1L);
            api.perform(MockMvcRequestBuilders.post("/quality/review/archive/manifest")
                    .contentType("application/json")
                    .content("{\"reviewIds\":["+ready.reviewId()+"],\"pageSize\":1,\"startDate\":\"2026-11-01\"}"))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.items[0].filename").value("24BAS0001-QC-P002-V1"));
            api.perform(mvc).andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.totals.findingCount").value(5));
            verifyReviewAnswers(query, api);
            api.perform(MockMvcRequestBuilders.get("/quality/review/get")
                     .param("reviewId",a.reviewId().toString()))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.version.snapshot.form.baseId").value("24BAS0001"));
            for(String group:List.of("SD","QC","PROJECT","MONTH","PLATFORM_PROJECT")) {
                filter.setGroupBy(group);
                assertFalse(((List<?>)query.summary(filter).get("groups")).isEmpty());
            }
            filter.setFindingType("DTS");filter.setPlatformCode("IMMUNE");
            assertEquals(3L,query.details(filter).getTotal());
            filter.setSheets("summary,reports");
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(2,wb.getNumberOfSheets());
                assertNotNull(wb.getSheet("审核清单"));
                assertNotNull(wb.getSheet("质量指标汇总"));
            }
            filter.setSheets(null);
            filter.setMode("UNKNOWN");
            assertThrows(RuntimeException.class,()->new QualityStatisticsExcelExporter(query,access).export(filter));
            filter.setMode("FINDINGS");
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(2,wb.getNumberOfSheets());
                assertEquals(1,wb.getSheet("统计").getRow(3).getCell(4).getNumericCellValue());
                assertEquals(5,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
            }
            var hit = query.exportData(filter).findings().get(0);
            filter.setSelectedFindings(List.of(hit.get("versionId")+":"+hit.get("findingNo")));
            filter.setSheets("findings");
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(1,wb.getNumberOfSheets());
                assertEquals(3,wb.getSheet("发现项明细").getPhysicalNumberOfRows());
            }
            filter.setKeyword("不存在的描述");
            assertThrows(RuntimeException.class,()->new QualityStatisticsExcelExporter(query,access).export(filter));
            filter.setSelectedFindings(null);filter.setKeyword(null);filter.setSheets(null);
            filter.setFindingType(null);filter.setPlatformCode(null);
            var replyForm=service.detail(a.reviewId(),null,null).version().snapshot().form();
            var line=replyForm.findings().get(1);
            var forgedLine=new Finding(line.findingKey(),line.itemKey(),line.findingType(),line.description(),"QC 预填",null,null,null);
            assertThrows(RuntimeException.class,()->write("update-confirmed",cmd(a,replyForm.withFindings(List.of(forgedLine)))));
            var revised=tx.execute(st->service.answer(new Answer(a.reviewId(),a.lockVersion(),
                    List.of(new FindingReply(line.findingKey(),"已确认第二项")))));
            assertThrows(RuntimeException.class,()->write("update-confirmed",cmd(a,replyForm)));
            assertNull(revised.draftId());
            var incomplete = new QualityArchiveReqVO();
            incomplete.setReplyStatus("部分回复");
            incomplete.setReviewIds(List.of(a.reviewId()));
            var partialManifest=query.archive(incomplete);
            assertEquals(1,partialManifest.incomplete());
            assertEquals(revised.versionId(),partialManifest.items().get(0).versionId());
            assertThrows(RuntimeException.class,()->reviewApi.archiveFile(a.reviewId(),a.versionId(),"docx", a.reportNo()));
            var archivedPartial=reviewApi.archiveFile(a.reviewId(),revised.versionId(),"docx", a.reportNo()).getBody();
            var word=api.perform(MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString())).andReturn().getResponse();
            assertArrayEquals(archivedPartial,word.getContentAsByteArray());
            assertTrue(word.getHeader("Content-Disposition").contains("24BAS0001-QC-P001-V2.docx"));
            assertTrue(word.getContentType().contains("wordprocessingml"));
            var pdf=api.perform(MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString()).param("format","pdf")).andReturn().getResponse();
            assertEquals("application/pdf",pdf.getContentType());
            assertTrue(pdf.getHeader("Content-Disposition").contains("24BAS0001-QC-P001-V2.pdf"));
            var historical=api.perform(MockMvcRequestBuilders.get("/quality/review/download")
                    .param("reviewId",a.reviewId().toString()).param("versionId",a.versionId().toString()).param("format","pdf"))
                    .andReturn().getResponse();
            assertEquals("application/pdf",historical.getContentType());
            assertFalse(historical.getHeader("Content-Disposition").contains("-V2"));
            verify(converter,times(2)).toPdf(argThat((byte[] data)->data[0]=='P' && data[1]=='K'),eq("docx"));
            assertEquals(a.reportNo(),revised.reportNo());
            assertEquals("回复",service.diff(a.reviewId(), revised.versionId()).get(0).field());
            assertEquals(5L,query.details(filter).getTotal());
            assertNull(service.detail(a.reviewId(),a.versionId(),null).version().snapshot().form().findings().get(1).reply());
            var changedForm = form(1L, "2026-12-05", "DTS", "DTS", "DTS", "REPORT");
            verifyDirectEditOnly(query, revised, drafts, changedForm);
            assertEquals(5L, query.details(filter).getTotal());
            var v2 = write("update-confirmed", cmd(revised, changedForm));
            assertEquals(revised.versionNo() + 1, v2.versionNo());
            assertNull(v2.draftId());
            assertThrows(ServiceException.class, () -> write("update-confirmed", cmd(revised, changedForm)));
            assertEquals(0L, query.reviews(drafts).getTotal());
            assertEquals(a.reportNo(),v2.reportNo());
            assertEquals(1L,query.details(filter).getTotal());
            assertEquals(1,service.detail(a.reviewId(),a.versionId(),null).version().number());
            var events = service.history(a.reviewId(),1,20,null);
            assertTrue(events.size() >= 3);
            access.log("下载","24BAS0001",a.reviewId(),v2.versionId(),"Word");
            var older = service.history(a.reviewId(),1,2,(Long)events.get(0).get("id"));
            assertEquals(events.subList(1,3), older);
            assertEquals(older, service.history(a.reviewId(), 2, 2, null));
            assertFalse(service.diff(a.reviewId(), v2.versionId()).isEmpty());
            doReturn(4L).when(access).actor();
            assertEquals(0L,query.details(filter).getTotal());
            assertThrows(AccessDeniedException.class,()->service.read(a.reviewId(),false));
            doReturn(1L).when(access).actor();
            doReturn(2L).when(access).tenant();
            assertEquals(0L,query.reviews(filter).getTotal());
            assertThrows(AccessDeniedException.class,()->service.detail(a.reviewId(),a.versionId(),null));
            doReturn(1L).when(access).tenant();
            doReturn(true).when(access).all("review");
            assertEquals(1L,query.details(filter).getTotal());
            assertEquals("免疫",service.detail(a.reviewId(),a.versionId(),null).version().snapshot().platformName());
            write("void",cmd(v2,null));
            var excluded = new QualityArchiveReqVO();
            excluded.setReviewIds(List.of(v2.reviewId()));
            assertEquals(1, query.archive(excluded).skipped());
            assertTrue(query.archive(excluded).items().isEmpty());
            assertThrows(RuntimeException.class, () -> reviewApi.archiveFile(v2.reviewId(), v2.versionId(), "pdf", v2.reportNo()));
            assertThrows(ServiceException.class, () -> write("update-confirmed", cmd(v2, changedForm)));
            assertThrows(IllegalStateException.class,()->tx.execute(s->{
                assertEquals("24BAS0007-QC-P001", numbers.issue("24BAS0007"));
                throw new IllegalStateException("rollback");
            }));
            assertEquals(0, db.queryForObject("""
                    SELECT count(*) FROM quality_project_counter WHERE tenant_id=1 AND base_id='24BAS0007'
                    """, Integer.class), "首次发号发生异常时连同新计数行一起回滚");
            assertEquals("24BAS0007-QC-P001",create(form(7L,"2026-12-02")).reportNo());
            for(int last:List.of(9,99,999)) {
                db.update("UPDATE quality_project_counter SET last_no=? WHERE base_id='24BAS0007' AND tenant_id=1",last);
                if(last==999) assertThrows(RuntimeException.class,()->create(form(7L,"2026-12-02")));
                else assertEquals("24BAS0007-QC-P"+String.format("%03d",last+1),create(form(7L,"2026-12-02")).reportNo());
            }
            var other=form(2L,"2026-11-14","OTHER");
            var wrong=new ReviewForm(other.baseId(),"IMMUNE",1L,2L,other.reviewDate(),other.sentDate(),other.dueDate(),
                    false,"迟交",true,null,false,"页数不同",true,other.items(),other.findings(),other.response());
            var second=create(wrong);
            assertEquals("24BAS0002-QC-P002",second.reportNo());
            db.update("INSERT INTO reagent_item (id,base_id,tenant_id,city_id) VALUES (2,'24BAS0002',1,1)");
            assertEquals(List.of(Map.of("baseId","24BAS0002","platformCode","IMMUNE")),service.options("0002",1,30,true).get("defaults"));
            assertEquals(List.of(),service.options("0002",1,30,false).get("defaults"));
            var byProject=new QualityQueryReqVO();
            byProject.setBaseId("24BAS0002");
            byProject.setStartDate(filter.getStartDate());
            byProject.setEndDate(filter.getEndDate());
            assertEquals(2,((List<?>)query.summary(byProject).get("groups")).size());
            byProject.setKind("PROJECT");
            assertEquals(1L,query.details(byProject).getTotal());
            assertTrue(query.details(byProject).getList().get(0).get("platformName").toString().contains("、"));
            byProject.setPlatformCode("FLOW");
            assertEquals(1L,query.reviews(byProject).getTotal());
            var current=service.detail(second.reviewId(),null,null).version().snapshot().form();
            var changed=new ReviewForm(current.baseId(),"FLOW",current.sdUserId(),current.qcUserId(),current.reviewDate(),
                    current.sentDate(),current.dueDate(),current.submittedOnTime(),current.submitReason(),current.reviewedOnTime(),
                    current.reviewReason(),current.pagesMatch(),current.pagesReason(),true,current.items(),current.findings(),current.response());
            var editedPlatform=write("update-confirmed",cmd(second,changed));
            assertEquals(second.reportNo(),editedPlatform.reportNo());
            assertEquals("统计平台",service.diff(second.reviewId(), editedPlatform.versionId()).get(0).field());
            assertEquals("免疫",service.detail(second.reviewId(),second.versionId(),null).version().snapshot().platformName());
            assertEquals(2L,query.reviews(byProject).getTotal());
            assertEquals(List.of(Map.of("baseId","24BAS0002","platformCode","FLOW")),service.options("0002",1,30,true).get("defaults"));
            var third=create(wrong);
            write("void",cmd(third,null));
            assertEquals(List.of(Map.of("baseId","24BAS0002","platformCode","FLOW")),service.options("0002",1,30,true).get("defaults"));
            var pending=form(9L,"2026-11-03","DTS","DTS")
                    .withResponse(new Response(true,List.of(5L,6L),null,false,null,null,null,null));
            var firstKey=pending.findings().get(0).findingKey();
            var secondKey=pending.findings().get(1).findingKey();
            var noPeople=pending.withResponse(new Response(true,List.of(),"",false,null,null,null,null));
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noPeople)));
            var noDate=new ReviewForm("24BAS0009","IMMUNE",1L,2L,"2026-11-03","2026-11-03",null,null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),pending.response());
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noDate)));
            clearInvocations(publisher);
            var assigned=create(pending);
            verify(publisher).publishEvent(new QualityReplyReminderEvent(
                    1L, assigned.reviewId(), pending.baseId(), assigned.reportNo(), ON_TIME_DUE, 2, List.of(5L, 6L)));
            var inbox=new QualityQueryReqVO();
            inbox.setBaseId("24BAS0009");
            inbox.setReplyStatus("待回复");
            assertEquals(0,query.replies(inbox).getTotal());
            assertThrows(AccessDeniedException.class,()->service.replyDetail(assigned.reviewId()));
            doReturn(5L).when(access).actor();
            assertEquals(1,query.replies(inbox).getTotal());
            var initial=service.replyDetail(assigned.reviewId()).version().snapshot().form();
            assertFalse(initial.response().submitted());
            assertNull(initial.findings().get(0).reply());
            assertNull(initial.findings().get(1).reply());
            assertEquals(0,query.replies(inbox).getList().get(0).get("repliedCount"));
            for(var invalid:List.of(
                    List.of(new FindingReply(firstKey,"重复"),new FindingReply(firstKey,"重复")),
                    List.of(new FindingReply(UUID.randomUUID(),"其他发现"),new FindingReply(secondKey,"回复")),
                    List.of(new FindingReply(firstKey," "),new FindingReply(secondKey,null)))) {
                assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(new Answer(assigned.reviewId(),assigned.lockVersion(),invalid))));
            }
            var answer=new Answer(assigned.reviewId(),assigned.lockVersion(),List.of(new FindingReply(firstKey,"已核对签字")));
            var partial=tx.execute(st->service.answer(answer));
            assertEquals(0,query.replies(inbox).getTotal());
            inbox.setReplyStatus("部分回复");
            var partialRow=query.replies(inbox).getList().get(0);
            assertEquals(1,partialRow.get("repliedCount"));
            assertEquals(2,partialRow.get("findingCount"));
            assertEquals("部分回复",partialRow.get("replyStatus"));
            assertFalse(service.replyDetail(assigned.reviewId()).version().snapshot().form().response().submitted());
            doReturn(1L).when(access).actor();
            filter.setBaseId("24BAS0009");
            filter.setMode("FULL");
            filter.setGroupBy("PLATFORM_PROJECT");
            var partialTotals=(Map<?,?>)query.summary(filter).get("totals");
            assertEquals(1L,partialTotals.get("partialCount"));
            filter.setReplyStatus("部分回复");
            assertEquals(1L, query.reviews(filter).getTotal());
            assertEquals(2L, query.details(filter).getTotal());
            filter.setReplyStatus("已回复");
            assertEquals(0L, query.reviews(filter).getTotal());
            assertEquals(0L, query.details(filter).getTotal());
            filter.setReplyStatus(null);
            assertEquals(0L,partialTotals.get("pendingCount"));
            assertEquals(0L,partialTotals.get("answeredCount"));
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(new QualityStatisticsExcelExporter(query,access).export(filter)))) {
                assertEquals(1,wb.getSheet("质量指标汇总").getRow(2).getCell(19).getNumericCellValue());
                assertEquals("部分回复",wb.getSheet("审核清单").getRow(2).getCell(19).getStringCellValue());
                assertEquals("1/2",wb.getSheet("审核清单").getRow(2).getCell(22).getStringCellValue());
            }
            doReturn(6L).when(access).actor();
            assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(answer)));
            assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(new Answer(assigned.reviewId(),
                    partial.lockVersion(),List.of(new FindingReply(firstKey," "),new FindingReply(secondKey,"测试"))))));
            assertThrows(RuntimeException.class,()->tx.execute(st->service.answer(new Answer(assigned.reviewId(),
                    partial.lockVersion(),answer.replies()))));
            var done=tx.execute(st->service.answer(new Answer(assigned.reviewId(),partial.lockVersion(),
                    List.of(new FindingReply(secondKey,"补齐日期")))));
            assertEquals(assigned.reportNo(),done.reportNo());
            assertEquals(0,query.replies(inbox).getTotal());
            inbox.setReplyStatus("待回复");
            var answered=service.replyDetail(assigned.reviewId()).version().snapshot();
            assertTrue(answered.form().response().submitted());
            assertEquals(6L,answered.form().response().authorId());
            assertEquals(5L,answered.form().findings().get(0).replyAuthorId());
            assertEquals(6L,answered.form().findings().get(1).replyAuthorId());
            assertNotNull(answered.form().findings().get(0).answeredAt());
            assertEquals("已核对签字",answered.form().findings().get(0).reply());
            assertEquals("补齐日期",answered.form().findings().get(1).reply());
            placeholderSample("answered.docx", answered, assigned.reportNo());
            var doc=new QualityReviewWordRenderer().render("v6",answered,assigned.reportNo());
            sample("answered.docx",doc);
            try(var zip=new ZipInputStream(new ByteArrayInputStream(doc))) {
                for(ZipEntry e;(e=zip.getNextEntry())!=null;) if("word/document.xml".equals(e.getName())) {
                    String xml=new String(zip.readAllBytes(),StandardCharsets.UTF_8);
                    assertEquals(2,xml.split("Response",-1).length-1);
                    assertTrue(xml.indexOf("已核对签字")>xml.indexOf("1．发现") && xml.indexOf("已核对签字")<xml.indexOf("2．发现"));
                    assertTrue(xml.indexOf("补齐日期")>xml.indexOf("2．发现"));
                }
            }
            doReturn(1L).when(access).actor();
            var bytes=new QualityStatisticsExcelExporter(query,access).export(filter);
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                assertEquals("已核对签字",wb.getSheet("统计").getRow(3).getCell(8).getStringCellValue());
                assertEquals("补齐日期",wb.getSheet("统计").getRow(4).getCell(8).getStringCellValue());
                assertEquals("补齐日期",wb.getSheet("发现项明细").getRow(3).getCell(6).getStringCellValue());
                assertEquals("模拟人员5",wb.getSheet("发现项明细").getRow(2).getCell(15).getStringCellValue());
                assertEquals("模拟人员6",wb.getSheet("发现项明细").getRow(3).getCell(15).getStringCellValue());
                assertEquals(answered.form().findings().get(0).answeredAt(),wb.getSheet("发现项明细").getRow(2).getCell(16).getStringCellValue());
                assertFalse(wb.getSheet("统计").getMergedRegions().stream().anyMatch(r->"I4:I5".equals(r.formatAsString())));
                assertEquals("已回复",wb.getSheet("审核清单").getRow(2).getCell(19).getStringCellValue());
            }
            // Old clients cannot mark a report answered on behalf of the assignee.
            var forged=pending.withResponse(new Response(true,List.of(5L),null,true,null,9L,"假姓名","假时间"));
            var created=create(forged);
            verify(publisher).publishEvent(new QualityReplyReminderEvent(
                    1L, created.reviewId(), pending.baseId(), created.reportNo(), ON_TIME_DUE, 2, List.of(5L)));
            var actual=service.detail(created.reviewId(),null,null).version().snapshot().form().response();
            assertFalse(actual.submitted());
            assertNull(actual.authorId());
            assertNull(actual.answeredAt());
            doReturn(5L).when(access).actor();
            var allReplies=new QualityQueryReqVO();
            assertEquals(List.of("待回复","已回复"),query.replies(allReplies).getList().stream()
                    .map(row->row.get("replyStatus")).toList());
            assertEquals(1,query.replies(inbox).getTotal());
            allReplies.setPageSize(1);
            allReplies.setPageNo(2);
            assertEquals(done.reviewId(),query.replies(allReplies).getList().get(0).get("reviewId"));
            allReplies.setPageNo(1);
            allReplies.setReplyStatus("已回复");
            assertEquals(1,query.replies(allReplies).getTotal());
            doReturn(1L).when(access).actor();
            clearInvocations(publisher);
            var reassigned=pending.withResponse(new Response(true,List.of(5L),null,false,null,null,null,null));
            var retained=write("update-confirmed",cmd(done,reassigned));
            var preserved=service.detail(done.reviewId(),null,null).version().snapshot().form().response();
            assertTrue(preserved.submitted());
            assertEquals(6L,preserved.authorId());
            assertEquals(answered.form().response().answeredAt(),preserved.answeredAt());
            doReturn(6L).when(access).actor();
            assertThrows(AccessDeniedException.class,()->service.replyDetail(done.reviewId()));
            doReturn(1L).when(access).actor();
            var first=pending.findings().get(0);
            var secondLine=pending.findings().get(1);
            var sorted=write("update-confirmed",cmd(retained,reassigned.withFindings(List.of(secondLine,first))));
            assertTrue(service.detail(done.reviewId(),null,null).version().snapshot().form().response().submitted());
            var corrected=new Finding(firstKey,first.itemKey(),first.findingType(),"更正第一个问题");
            verifyNoInteractions(publisher); // 单独改派或排序不会发信
            var editCommand = cmd(sorted, reassigned.withFindings(List.of(secondLine, corrected)));
            var editedReport = write("update-confirmed", editCommand);
            assertEquals(editedReport, write("update-confirmed", editCommand));
            var remindCurrent = new QualityReplyReminderEvent(1L, done.reviewId(), pending.baseId(), done.reportNo(),
                    ON_TIME_DUE, 2, List.of(5L));
            verify(publisher).publishEvent(remindCurrent);
            verifyNoMoreInteractions(publisher);
            clearInvocations(publisher);
            var reopened=service.detail(done.reviewId(),null,null).version().snapshot().form();
            assertFalse(reopened.response().submitted());
            assertEquals("补齐日期",reopened.findings().get(0).reply());
            assertNull(reopened.findings().get(1).reply());
            assertEquals("已核对签字",service.detail(done.reviewId(),done.versionId(),null).version().snapshot().form().findings().get(0).reply());
            var reduced=write("update-confirmed",cmd(editedReport,reassigned.withFindings(List.of(secondLine))));
            assertTrue(service.detail(done.reviewId(),null,null).version().snapshot().form().response().submitted());
            verifyNoInteractions(publisher); // 仅删除一条，仍有发现项
            var added=new Finding(UUID.randomUUID(),secondLine.itemKey(),"DTS","追加问题");
            write("update-confirmed",cmd(reduced,reassigned.withFindings(List.of(secondLine,added))));
            verify(publisher).publishEvent(remindCurrent);
            verifyNoMoreInteractions(publisher);
            assertFalse(service.detail(done.reviewId(),null,null).version().snapshot().form().response().submitted());
            var noReply=new ReviewForm("24BAS0009","IMMUNE",1L,2L,"2026-11-11","2026-11-11","2026-11-18",null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),new Response(false,List.of(),null,false,null,null,null,null));
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,noDate.withResponse(noReply.response()))));
            var cleanWithoutDate=new ReviewForm("24BAS0009","IMMUNE",1L,2L,"2026-11-03","2026-11-03",null,null,null,
                    null,null,null,null,false,pending.items(),List.of(),null);
            assertThrows(RuntimeException.class,()->write("save-draft",cmd(null,cleanWithoutDate)));
            assertThrows(RuntimeException.class,()->create(noReply));
            // 分批回复、修改回复、QC 修改或重新指派均不是首次提交。
            verifyNoMoreInteractions(publisher);
            var exempt=create(form(9L,"2026-11-11"));
            var exemptForm=service.detail(exempt.reviewId(),null,null).version().snapshot().form();
            assertNull(exemptForm.response());
            assertEquals(ON_TIME_DUE,exemptForm.dueDate());
            assertThrows(AccessDeniedException.class,()->service.replyDetail(exempt.reviewId()));
            assertThrows(RuntimeException.class,()->create(noReply.withResponse(new Response(true,List.of(),"",false,null,null,null,null))));
            assertEquals(1L,((Map<?,?>)query.summary(filter).get("totals")).get("exemptCount"));
            // 只要还有未回复且未登记延期的到期发现项，报告就要出现在逾期列表。
            var late=new ReviewForm("24BAS00010","IMMUNE",1L,2L,"2020-02-03","2020-02-03","2020-02-10",null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),pending.response());
            var lateReport=create(late);
            insertLegacyRevision(lateReport);
            // 同一项目、同一天发送，截止日为今天的另一份报告尚未逾期。
            String today = ReviewForm.today().toString();
            var dueToday = create(new ReviewForm("24BAS00010","IMMUNE",1L,2L,late.reviewDate(),late.sentDate(),today,null,null,
                    null,null,null,null,true,pending.items(),pending.findings(),pending.response()));
            verifyReplyTableCache(reviewApi, lateReport, renderer, converter);
            var overdue=new QualityQueryReqVO();
            overdue.setOverdue(true);
            overdue.setBaseId("24BAS00010");
            assertEquals(List.of(lateReport.reviewId()), query.reviews(overdue).getList().stream()
                    .map(row -> row.get("reviewId")).toList());
            var lateFindings = new QualityQueryReqVO().setBaseId("24BAS00010").setOverdue(true)
                    .setStartDate(LocalDate.parse(late.sentDate())).setEndDate(LocalDate.parse(late.sentDate()))
                    .setKind("FINDING").setMode("FINDINGS").setSheets("findings").setIncludeTrend(false);
            assertEquals(2L, query.details(lateFindings).getTotal());
            verifyManualReminder(query, publisher, lateReport, exempt);
            var currentLate = verifyNormalReplyPermission(query, lateReport, firstKey, lateFindings);
            doReturn(5L).when(access).actor();
            assertEquals(1,query.replies(overdue).getTotal());
            // 被指定回复不代表获得该报告的 QC 统计权限。
            assertEquals(0L, query.details(lateFindings).getTotal());
            assertTrue(query.exportData(lateFindings).findings().isEmpty());
            assertThrows(ServiceException.class, () -> tx.execute(st -> service.answer(new Answer(lateReport.reviewId(),
                    currentLate.lockVersion(), List.of(new FindingReply(secondKey, "不能跳过延期信息"))))));
            assertThrows(ServiceException.class, () -> tx.execute(st -> service.answer(new Answer(lateReport.reviewId(),
                    currentLate.lockVersion(), List.of(new FindingReply(firstKey, null, today, " "))))));
            var scheduled = tx.execute(st -> service.answer(new Answer(lateReport.reviewId(), currentLate.lockVersion(),
                    List.of(new FindingReply(firstKey, "", today, "待补充记录")))));
            var scheduledVersion = service.replyDetail(scheduled.reviewId());
            assertNull(scheduledVersion.version().snapshot().form().findings().get(0).answeredAt());
            assertNull(scheduledVersion.version().snapshot().form().response().authorId());
            var scheduledRow = query.replies(overdue).getList().get(0);
            assertEquals("待回复", scheduledRow.get("replyStatus"));
            assertEquals(1, scheduledRow.get("latePendingCount"));
            assertEquals(1, scheduledRow.get("deferredPendingCount"));
            assertEquals(today, scheduledRow.get("nextExpectedDate"));
            assertEquals(0, scheduledRow.get("pastExpectedCount"));
            assertEquals(today, scheduledRow.get("asOfDate"));
            assertFalse(scheduledVersion.getFindingTimings().get(firstKey).overdue());
            assertTrue(scheduledVersion.getFindingTimings().get(secondKey).overdue());
            assertTrue(cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(scheduledVersion).contains("findingTimings"));
            doReturn(1L).when(access).actor();
            verifyReleaseOfRegisteredPlan(query, scheduled, firstKey, secondKey, lateFindings);
            verifyOverdueFindings(query, lateFindings, scheduled.versionId());
            doReturn(5L).when(access).actor();
            var part=tx.execute(st->service.answer(new Answer(lateReport.reviewId(),scheduled.lockVersion(),
                    List.of(new FindingReply(secondKey,"先回第二条",today,"等待复核")))));
            var deferred = new QualityQueryReqVO().setBaseId("24BAS00010").setDeferred(true);
            assertEquals(0L, query.replies(overdue).getTotal());
            assertEquals("部分回复",query.replies(deferred).getList().get(0).get("replyStatus"));
            doReturn(1L).when(access).actor();
            assertEquals(0L, query.reviews(overdue).getTotal());
            var deferredRow = query.reviews(deferred).getList().get(0);
            assertEquals("部分回复", deferredRow.get("replyStatus"));
            assertEquals(false, deferredRow.get("overdue"));
            assertEquals(2, deferredRow.get("deferredCount"));
            assertEquals(1, deferredRow.get("deferredPendingCount"));
            lateFindings.setOverdue(null).setOverdueType("DEFERRED");
            assertEquals(2L, query.details(lateFindings).getTotal());
            assertEquals(1L, query.details(lateFindings.setOverdueType("DEFERRING")).getTotal());
            verifyOverdueQueue(query, part, dueToday, today, lateFindings.getStartDate());
            assertThrows(ServiceException.class, () -> write("remind", cmd(lateReport, null)));
            assertTrue(canRemind(query, part));
            var reminder = cmd(part, null);
            clearInvocations(publisher);
            assertEquals(part, write("remind", reminder));
            // HTTP 重试同一个请求标识，不能再投递一次。
            api.perform(MockMvcRequestBuilders.post("/quality/review/remind").contentType("application/json")
                    .content(cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(reminder)))
                    .andExpect(MockMvcResultMatchers.status().isOk());
            verify(publisher).publishEvent(new QualityReplyReminderEvent(
                    1L, part.reviewId(), late.baseId(), part.reportNo(), late.dueDate(), 2, List.of(5L, 6L)));
            verifyNoMoreInteractions(publisher);
            doReturn(5L).when(access).actor();
            var complete=tx.execute(st->service.answer(new Answer(part.reviewId(),part.lockVersion(),
                    List.of(new FindingReply(firstKey,"第一条")))));
            assertEquals(0,query.replies(overdue).getTotal());
            doReturn(1L).when(access).actor();
            assertEquals(0L, query.reviews(overdue).getTotal());
            assertFalse(canRemind(query, complete));
            assertThrows(ServiceException.class, () -> write("remind", cmd(complete, null)));
            verifyNoMoreInteractions(publisher);
            assertEquals(0L, query.details(lateFindings).getTotal());
            assertEquals(2L, query.details(lateFindings.setOverdueType("DEFERRED")).getTotal());
            lateFindings.setOverdueType(null).setOverdue(true);
            assertEquals(0L, query.details(lateFindings).getTotal());
            assertTrue(query.exportData(lateFindings).findings().isEmpty());
            doReturn(6L).when(access).actor();
            var correctedLate = tx.execute(st->service.answer(new Answer(complete.reviewId(),complete.lockVersion(),
                    List.of(new FindingReply(firstKey,"更正第一条")))));
            var fixed=service.replyDetail(complete.reviewId()).version().snapshot().form();
            assertTrue(fixed.response().submitted());
            assertEquals(6L,fixed.findings().get(0).replyAuthorId());
            assertEquals(5L,fixed.findings().get(1).replyAuthorId());
            assertEquals("待补充记录", fixed.findings().get(0).overdueReason());
            assertNotNull(fixed.findings().get(0).firstAnsweredAt());
            assertFalse(service.replyDetail(correctedLate.reviewId()).getFindingTimings().get(firstKey).overdue());
            verifyLateAfterReply(query, dueToday, firstKey);
            verifyPlannedReplyAndConclusionNotice(query, publisher);
            doReturn(1L).when(access).actor();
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
                        tx.execute(st->service.answer(new Answer(race.reviewId(),race.lockVersion(),List.of(new FindingReply(firstKey,"回复人 "+id)))));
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
                assertEquals(Set.of("24BAS0003-QC-P001","24BAS0003-QC-P002"),Set.of(jobs.get(0).get(),jobs.get(1).get()));
            } finally {pool.shutdownNow();}
        } finally {files.shutdown(); TenantContextHolder.clear();}
    }

    private void verifyTenantIsolation(QualityQuery query, QualityReviewController api,
                                       ApplicationEventPublisher publisher, QualityOpeningService opening,
                                       QualityProjectService projects, QualityTemplateService templates) {
        // 复用同一操作人、项目和回复人，确保隔离来自租户边界而非仅本人可见或不同编号。
        long originalTenant = access.tenant();
        doReturn(true).when(access).all(anyString());
        try {
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                db.update("INSERT INTO quality_tenant (tenant_id) VALUES (123), (124) ON CONFLICT DO NOTHING");
                var shared = form(8L, "2026-11-05", "DTS");
                TenantContextHolder.setTenantId(123L);
                var sh = create(shared);
                assertEquals("tpl3-sh", service.detail(sh.reviewId(), null, null).version().templateVersion());
                TenantContextHolder.setTenantId(124L);
                var nb = create(shared);
                assertEquals("tpl3", service.detail(nb.reviewId(), null, null).version().templateVersion());
                assertEquals("24BAS0008-QC-P001", sh.reportNo());
                assertEquals(sh.reportNo(), nb.reportNo());
                assertNotEquals(sh.reviewId(), nb.reviewId());
                checkTenantReports(query, api, 124L, nb, sh);
                TenantContextHolder.setTenantId(123L);
                checkTenantReports(query, api, 123L, sh, nb);
                assertEquals("24BAS0008-QC-P002", create(shared).reportNo());
                TenantContextHolder.setTenantId(124L);
                assertEquals("24BAS0008-QC-P002", create(shared).reportNo());
                verifyManualProjectAndCellPlatform(query, opening, projects);
                verifyTemplatePinning(templates, sh, shared.findings().get(0));
                verifyNumberShift(opening, query, api, sh, shared);
                TenantContextHolder.setTenantId(124L);
                assertEquals(nb.reportNo(), service.detail(nb.reviewId(), null, null).review().reportNo());
                assertEquals("24BAS0008-QC-P003", opening.get("24BAS0008").nextNo());
                verifyTextProjectAndDisabledSource(query, projects, opening);
            });
        } finally {
            TenantContextHolder.setTenantId(originalTenant);
            doReturn(false).when(access).all(anyString());
            clearInvocations(publisher);
        }
    }

    private void verifyNumberShift(QualityOpeningService adjustments, QualityQuery query,
                                   QualityReviewController api, Result first, ReviewForm shared) {
        var opening = BigDecimal.valueOf(20);
        var request = new Request("24BAS0008", 2, opening, "SHIFT", null, null, false);
        var stale = adjustments.preview(request);
        var id = first.reviewId();
        var before = service.replyDetail(id);
        // 预览后有新回复，即使发号计数仍是 2，也必须重新核对。
        service.answer(new Answer(id, before.review().lockVersion(),
                List.of(new FindingReply(shared.findings().get(0).findingKey(), "已再次核对"))));
        assertThrows(ServiceException.class, () -> adjustments.adjust(
                new Request("24BAS0008", 2, opening, "SHIFT", stale.token(), "补录历史编号", true)));
        var latest = service.detail(id, null, null).version();
        var original = service.detail(id, first.versionId(), null).version();
        // 先生成首版和最新回复版缓存，顺延后两份都必须按新号重新生成。
        for (var version : List.of(original, latest)) {
            checkNumberedDownload(api, id, version, first.reportNo());
        }
        var day = LocalDate.parse(shared.sentDate());
        var filter = new QualityQueryReqVO().setBaseId("24BAS0008").setStartDate(day).setEndDate(day).setIncludeTrend(false);
        var totals = query.summary(filter).get("totals");
        var preview = adjustments.preview(request);
        assertEquals(2, preview.changes().size());
        assertEquals("24BAS0008-QC-P023", preview.nextNo());
        var command = new Request("\u00a024BAS0008\ufeff", 2, opening, "SHIFT", preview.token(), "补录历史编号", true);
        assertEquals(22, adjustments.adjust(command).lastNo());
        assertThrows(ServiceException.class, () -> adjustments.adjust(command));
        var now = service.detail(id, null, null);
        assertEquals("24BAS0008-QC-P021", now.review().reportNo());
        assertEquals(latest, now.version(), "顺延不发布新版本，也不改变回复快照");
        assertEquals(totals, query.summary(filter).get("totals"));
        assertEquals(Set.of("24BAS0008-QC-P021", "24BAS0008-QC-P022"), new HashSet<>(query.details(filter)
                .getList().stream().map(row -> row.get("reportNo")).toList()));
        var number = now.review().reportNo();
        assertThrows(ServiceException.class, () -> api.archiveFile(id, latest.id(), "docx", first.reportNo()));
        assertThrows(ServiceException.class, () -> api.download(id, original.id(), original.number(), "docx", first.reportNo()));
        for (var version : List.of(original, before.version(), latest)) {
            var detail = service.detail(id, version.id(), null);
            assertEquals(number, detail.review().reportNo());
            assertEquals(version.number(), detail.version().number());
            assertEquals(version.id(), detail.version().id());
            assertEquals(version.snapshot(), detail.version().snapshot());
            checkNumberedDownload(api, id, version, number);
        }
        assertDoesNotThrow(() -> {
            var current = api.archiveFile(id, latest.id(), "docx", number);
            checkPlaceholderReport(current.getBody(), latest.snapshot(), number);
        });
        var third = create(shared);
        assertEquals(preview.nextNo(), third.reportNo());
        write("void", cmd(third, null));
        verifyOverlappingShift(adjustments, shared, now, third, api);
    }

    private void verifyOverlappingShift(QualityOpeningService adjustments, ReviewForm form,
                                        QualityReviewService.Detail first, Result third, QualityReviewController api) {
        var id = first.review().id();
        String base = first.version().snapshot().baseId();
        var advance = new Request(base, 23, BigDecimal.valueOf(30), "ADVANCE", null, null, false);
        var start = adjustments.preview(advance);
        assertTrue(start.changes().isEmpty());
        assertThrows(ServiceException.class, () -> adjustments.adjust(
                new Request(base, 23, advance.lastNo(), advance.mode(), start.token(), " ", false)));
        assertEquals(base + "-QC-P031", adjustments.adjust(
                new Request(base, 23, advance.lastNo(), advance.mode(), start.token(), "预留线下号", false)).nextNo());
        assertEquals(first, service.detail(id, null, null));
        var fourth = create(form);
        assertEquals(base + "-QC-P031", fourth.reportNo());
        for (String invalid : List.of("20", "21.5", "990")) {
            assertThrows(ServiceException.class, () -> adjustments.preview(
                    new Request(base, 31, new BigDecimal(invalid), "SHIFT", null, null, false)));
        }
        var overlap = new Request(base, 31, BigDecimal.valueOf(21), "SHIFT", null, null, false);
        var plan = adjustments.preview(overlap);
        assertEquals(1, plan.offset());
        assertEquals(List.of("022", "023", "024", "032"), plan.changes().stream()
                .map(c -> c.newNo().substring(c.newNo().length() - 3)).toList());
        var state = adjustments.adjust(new Request(base, 31, overlap.lastNo(), "SHIFT", plan.token(), "补一份旧报告", true));
        assertEquals(base + "-QC-P033", state.nextNo());
        assertEquals(base + "-QC-P022", service.detail(id, null, null).review().reportNo());
        var cancelled = service.detail(third.reviewId(), third.versionId(), null).review();
        assertEquals("VOID", cancelled.status());
        assertEquals(base + "-QC-P024", cancelled.reportNo());
        assertEquals(base + "-QC-P032", service.detail(fourth.reviewId(), null, null).review().reportNo());
        // 模拟顺延前已在队列中的旧任务，P022 现已属于另一份报告。
        var recipient = service.detail(id, null, null);
        checkNumberedDownload(api, id, recipient.version(), recipient.review().reportNo());
        var previousOwner = plan.changes().get(1);
        var stale = service.detail(previousOwner.reviewId(), null, null).version();
        assertDoesNotThrow(() -> reportFiles.get(new QualityReportFiles.Source(access.tenant(), stale.id(), stale.number(),
                previousOwner.oldNo(), stale.templateVersion(), stale.snapshot()), false));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM quality_review_file WHERE tenant_id=? AND version_id=?",
                Integer.class, access.tenant(), stale.id()));
        assertEquals(2, service.history(id, 1, 50, null).stream()
                .filter(e -> "编号顺延".equals(e.get("action"))).count());
        assertEquals(32, db.queryForObject("""
                SELECT last_no FROM quality_project_counter WHERE tenant_id=? AND base_id=?
                """, Integer.class, access.tenant(), base));
        assertEquals(plan.changes().stream().map(QualityOpeningService.Change::newNo).toList(), db.queryForList("""
                SELECT report_no FROM quality_review
                WHERE tenant_id=? AND base_id=? AND report_no IS NOT NULL ORDER BY report_no
                """, String.class, access.tenant(), base));
        var reverse = adjustments.preview(new Request(base, 32, BigDecimal.valueOf(20), "SHIFT", null, null, false));
        assertEquals(-1, reverse.offset());
        assertEquals(List.of("021", "022", "023", "031"), reverse.changes().stream()
                .map(c -> c.newNo().substring(c.newNo().length() - 3)).toList());
        assertEquals(base + "-QC-P032", adjustments.adjust(new Request(base, 32, BigDecimal.valueOf(20),
                "SHIFT", reverse.token(), "历史末号填大一位", true)).nextNo());
        assertEquals(base + "-QC-P023", service.detail(third.reviewId(), third.versionId(), null).review().reportNo());
        checkNumberedDownload(api, id, recipient.version(), base + "-QC-P021");
    }

    private void checkNumberedDownload(QualityReviewController api, long id, QualityReviewService.Version version,
                                       String number) {
        var file = assertDoesNotThrow(() -> api.download(id, version.id(), version.number(), "docx", number));
        var filename = number + "-V" + version.number() + ".docx";
        assertEquals(filename, file.getHeaders().getContentDisposition().getFilename());
        assertDoesNotThrow(() -> checkPlaceholderReport(file.getBody(), version.snapshot(), number));
        assertDoesNotThrow(() -> sample(filename, file.getBody()));
        var pdf = assertDoesNotThrow(() -> api.download(id, version.id(), version.number(), "pdf", number));
        var pdfName = number + "-V" + version.number() + ".pdf";
        assertEquals(pdfName, pdf.getHeaders().getContentDisposition().getFilename());
        assertTrue(db.queryForObject("""
                SELECT relative_path FROM quality_review_file
                WHERE tenant_id = ? AND version_id = ? AND format = 'pdf'
                """, String.class, access.tenant(), version.id()).endsWith("/" + pdfName));
        var path = db.queryForObject("""
                SELECT relative_path FROM quality_review_file
                WHERE tenant_id = ? AND version_id = ? AND format = 'docx'
                """, String.class, access.tenant(), version.id());
        assertTrue(path.endsWith("/" + filename), path);
    }

    private void verifyTextProjectAndDisabledSource(QualityQuery query, QualityProjectService projects,
                                                    QualityOpeningService opening) {
        String baseId = "24BAS0007721";
        db.update("INSERT INTO reagent_item(id,base_id,tenant_id,city_id) VALUES (7721,?,124,2),(7722,?,123,1)",
                "\ufeff " + baseId, baseId + "\u00a0");
        db.update("INSERT INTO reagent_item(id,base_id,tenant_id,city_id) VALUES (7723,?,124,2)", baseId + "ZZ");
        var page = projects.search(" " + baseId + "\u202f", 1, 1);
        assertEquals(2, page.getTotal(), "两条同号基础数据只返回一个项目，另有一个相似号");
        assertEquals(List.of(baseId), page.getList(), "精确项目号必须优先于相似号");
        assertEquals(List.of(baseId + "ZZ"), projects.search(baseId, 2, 1).getList());
        var draft = write("save-draft", cmd(null, form(7721L, "2026-11-05", "DTS")));
        assertEquals(1, draft.lockVersion());
        // 草稿和主表不一致时禁止消耗其他项目的号，修复前不能正式发布。
        db.update("UPDATE quality_review SET base_id='DIFFERENT' WHERE id=?", draft.reviewId());
        assertThrows(ServiceException.class, () -> write("confirm", cmd(draft, null)));
        assertEquals(0, opening.get(baseId).lastNo());
        assertEquals(0, opening.get("DIFFERENT").lastNo());
        db.update("UPDATE quality_review SET base_id=? WHERE id=?", baseId, draft.reviewId());
        // 来源全部停用或改名，不影响存量办理；同号手输仍接着已发末号递增。
        db.update("UPDATE reagent_item SET status=1 WHERE id IN (7721,7722,7723)");
        db.update("UPDATE reagent_item SET base_id='REPLACED' WHERE id=7721");
        var first = write("confirm", cmd(draft, null));
        var prior = service.detail(first.reviewId(), first.versionId(), null).version().snapshot().form();
        var updated = write("update-confirmed", cmd(first,
                prior.withResponse(new Response(true,List.of(5L),null,false,null,null,null,null))));
        assertEquals(2, updated.versionNo());
        assertEquals(ReviewForm.today(), service.detail(first.reviewId(), first.versionId(), null).version().frozenOn());
        var second = create(form(7721L, "2026-11-05"));
        assertEquals(List.of(baseId), projects.search(baseId, 1, 30).getList());
        assertEquals(0, db.queryForObject("""
                SELECT count(*) FROM quality_review_version
                WHERE tenant_id=? AND review_id=? AND (data->'form'->'projectId' IS NOT NULL OR data->'cityId' IS NOT NULL)
                """, Integer.class, access.tenant(), second.reviewId()));
        assertEquals(baseId + "-QC-P002", second.reportNo());
        assertEquals(2, opening.get(" " + baseId + "　").lastNo());
        var filter = new QualityQueryReqVO().setBaseId(baseId).setGroupBy("PROJECT").setIncludeTrend(false)
                .setStartDate(LocalDate.parse("2026-11-01")).setEndDate(LocalDate.parse("2026-11-30"));
        assertEquals(2, query.reviews(filter).getTotal());
        assertEquals(1, ((List<?>)query.summary(filter).get("groups")).size());
    }

    private void verifyTemplatePinning(QualityTemplateService templates, Result sh, Finding shFinding) {
        TenantContextHolder.setTenantId(123L);
        var shExample = assertDoesNotThrow(() -> templates.download("tpl3-sh"));
        assertArrayEquals(shExample, assertDoesNotThrow(templates::example));
        assertThrows(ServiceException.class, () -> templates.download("tpl3"));
        // 保存草稿时使用上海内置模板，首次正式提交时才确定此报告此后所有版本的模板。
        var form = form(9L, "2026-11-05", "DTS", "DTS");
        var draft = write("save-draft", cmd(null, form));
        var custom = templates.upload("tpl3-sh", new MockMultipartFile("file", "上海版.docx", null, shExample));
        assertFalse(custom.builtin());
        service.answer(new Answer(sh.reviewId(), sh.lockVersion(), List.of(new FindingReply(shFinding.findingKey(), "已查"))));
        assertEquals("tpl3-sh", service.detail(sh.reviewId(), null, null).version().templateVersion());
        var first = write("confirm", cmd(draft, null));
        assertEquals(custom.version(), service.detail(first.reviewId(), null, null).version().templateVersion());
        TenantContextHolder.setTenantId(124L);
        var nbExample = assertDoesNotThrow(() -> templates.download("tpl3"));
        assertFalse(Arrays.equals(shExample, nbExample));
        assertThrows(ServiceException.class, () -> templates.reset(custom.version()));
        TenantContextHolder.setTenantId(123L);
        var reset = templates.reset(custom.version());
        assertTrue(reset.builtin());
        assertArrayEquals(shExample, assertDoesNotThrow(() -> templates.download(reset.version())));
        assertEquals("tpl3-sh", templates.currentVersion());
        var finding = form.findings().get(0);
        var reply = service.answer(new Answer(first.reviewId(), first.lockVersion(),
                List.of(new FindingReply(finding.findingKey(), "已核对"))));
        assertEquals(custom.version(), service.detail(first.reviewId(), null, null).version().templateVersion());
        var revision = write("update-confirmed", cmd(reply, form.withFindings(List.of(finding))));
        assertEquals(custom.version(), service.detail(revision.reviewId(), null, null).version().templateVersion());
        assertEquals(custom.version(), service.detail(first.reviewId(), first.versionId(), null).version().templateVersion());
        var next = create(form);
        assertEquals("tpl3-sh", service.detail(next.reviewId(), null, null).version().templateVersion());
    }

    private void verifyManualProjectAndCellPlatform(QualityQuery query, QualityOpeningService opening,
                                                    QualityProjectService projects) {
        TenantContextHolder.setTenantId(123L);
        String number = "24BAS00088";
        var command = new QualityOpeningService.Command(" " + number + " ", BigDecimal.valueOf(25), 0);
        var state = opening.save(command);
        assertEquals(number, state.baseId());
        assertEquals(number + "-QC-P026", state.nextNo());
        assertEquals(state, opening.get(number));
        assertEquals(List.of(number), projects.search(number, 1, 10).getList());
        assertEquals(state, opening.save(command));

        var base = form(88L, "2026-11-05", "DTS");
        var cell = new ReviewForm("  " + number + "　", "CELL", base.sdUserId(), base.qcUserId(), base.reviewDate(), base.sentDate(),
                base.dueDate(), null, null, null, null, null, null, true, base.items(), base.findings(), base.response());
        var report = create(cell);
        assertEquals(number + "-QC-P026", report.reportNo());
        assertEquals("细胞", service.detail(report.reviewId(), null, null).version().snapshot().platformName());
        var day = LocalDate.parse(cell.sentDate());
        var filter = new QualityQueryReqVO().setBaseId(number).setPlatformCode("CELL").setIncludeTrend(false)
                .setStartDate(day).setEndDate(day).setMode("FINDINGS").setSheets("findings");
        assertEquals("细胞", query.reviews(filter).getList().get(0).get("platformName"));
        assertEquals("细胞", query.details(filter).getList().get(0).get("platformName"));
        var groups = (List<?>) query.summary(filter).get("groups");
        assertEquals(1, groups.size());
        assertEquals("细胞", ((Map<?, ?>) groups.get(0)).get("label"));
        assertEquals("细胞", query.exportData(filter).findings().get(0).get("platformName"));

        TenantContextHolder.setTenantId(124L);
        assertEquals(0L, projects.search(number, 1, 10).getTotal());
        assertEquals(0, opening.get(number).lastNo());
        assertEquals(0L, query.reviews(filter).getTotal());

        // 基础项目稍后同步。同号项目仅显示一次，计数仍由各租户独立维护。
        db.update("INSERT INTO reagent_item (id,base_id,tenant_id,city_id) VALUES (88,?,1,1)", number);
        assertEquals(List.of(number), projects.search("00088", 1, 10).getList());
        assertEquals(25, opening.save(command).lastNo());
        TenantContextHolder.setTenantId(123L);
        assertEquals(List.of(number), projects.search("00088", 1, 10).getList());
        assertEquals(List.of(Map.of("baseId", number, "platformCode", "CELL")),
                service.options(number, 1, 10, true).get("defaults"));
        assertEquals(number + "-QC-P027", create(cell).reportNo());
    }

    private void checkTenantReports(QualityQuery query, QualityReviewController api, long tenant,
                                    Result own, Result other) {
        var day = LocalDate.of(2026, 11, 5);
        var filter = new QualityQueryReqVO().setBaseId("24BAS0008").setStartDate(day).setEndDate(day)
                .setMode("FINDINGS").setSheets("findings").setIncludeTrend(false);
        for (var page : List.of(query.reviews(filter), query.replies(filter), query.details(filter))) {
            assertEquals(1L, page.getTotal());
            assertEquals(own.reviewId(), page.getList().get(0).get("reviewId"));
        }
        var totals = (Map<?, ?>) query.summary(filter).get("totals");
        assertEquals(1L, totals.get("reportCount"));
        assertEquals(1, ((Number) totals.get("findingCount")).intValue());
        assertEquals(List.of(own.reviewId()), query.exportData(filter).findings().stream()
                .map(row -> row.get("reviewId")).toList());
        assertEquals(own.versionId(), service.replyDetail(own.reviewId()).version().id());
        assertThrows(AccessDeniedException.class, () -> service.detail(other.reviewId(), null, null));
        assertThrows(AccessDeniedException.class, () -> service.replyDetail(other.reviewId()));
        assertThrows(AccessDeniedException.class, () -> api.archiveFile(other.reviewId(), other.versionId(), "docx", other.reportNo()));
        var archive = new QualityArchiveReqVO();
        archive.setReviewIds(List.of(own.reviewId(), other.reviewId()));
        var items = query.archive(archive).items();
        assertEquals(1, items.size());
        assertEquals(own.versionId(), items.get(0).versionId());
        assertEquals(List.of(Long.toString(tenant), "2026年", "免疫", "24BAS0008"), items.get(0).directory());
        assertEquals("24BAS0008-QC-P001-V1", items.get(0).filename());
    }

    private static boolean canRemind(QualityQuery query, Result report) {
        return query.reviews(new QualityQueryReqVO().setReportNo(report.reportNo())).getList().stream()
                .filter(row -> report.reviewId().equals(row.get("reviewId")))
                .map(row -> (Set<?>) row.get("allowedActions")).findFirst().orElseThrow().contains("remind");
    }

    private void verifyManualReminder(QualityQuery query, ApplicationEventPublisher publisher,
                                      Result report, Result exempt) {
        clearInvocations(publisher);
        assertTrue(canRemind(query, exempt));
        var notice = cmd(exempt, null);
        assertEquals(exempt, write("remind", notice));
        assertEquals(exempt, write("remind", notice));
        var items = service.detail(exempt.reviewId(), null, null).version().snapshot().form().items();
        verify(publisher).publishEvent(new QualityNoFindingNoticeEvent(1L, exempt.reviewId(), "24BAS0009",
                exempt.reportNo(), 1L, "模拟人员2", "2026-11-11", items));
        verifyNoMoreInteractions(publisher);
        clearInvocations(publisher);
        doReturn(false).when(access).can("review:confirm");
        assertFalse(canRemind(query, report));
        assertThrows(AccessDeniedException.class, () -> write("remind", cmd(report, null)));
        doReturn(true).when(access).can("review:confirm");
        doReturn(false).when(access).all("review");
        doReturn(5L).when(access).actor();
        assertThrows(AccessDeniedException.class, () -> write("remind", cmd(report, null)));
        doReturn(1L).when(access).actor();
        doReturn(true).when(access).all("review");
        verifyNoInteractions(publisher);

        assertTrue(canRemind(query, report));
        // 伪造表单不能替换实际回复人、截止日或发现项数量。
        var command = cmd(report, form(1L, "2026-11-05"));
        assertEquals(report, write("remind", command));
        assertEquals(report, write("remind", command));
        verify(publisher).publishEvent(new QualityReplyReminderEvent(
                1L, report.reviewId(), "24BAS00010", report.reportNo(), "2020-02-10", 2, List.of(5L, 6L)));
        verifyNoMoreInteractions(publisher);
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM quality_review_event WHERE tenant_id=1 AND review_id=?
                AND version_id=? AND action='邮件提醒'
                """, Integer.class, report.reviewId(), report.versionId()));
    }

    private void verifyOverdueQueue(QualityQuery query, Result older, Result newer, String today, LocalDate sent) {
        // 次日新报告逾期，旧报告只提示超过预计完成日期。已答复条目不计入任何待处理提醒。
        LocalDate tomorrow = LocalDate.parse(today).plusDays(1);
        try (var clock = mockStatic(ReviewForm.class, CALLS_REAL_METHODS)) {
            clock.when(ReviewForm::today).thenReturn(tomorrow);
            var filter = new QualityQueryReqVO().setBaseId("24BAS00010").setStartDate(sent).setEndDate(sent)
                    .setKind("REPORT").setSheets("reports").setOverdue(true);
            assertEquals(List.of(newer.reviewId()), query.reviews(filter).getList().stream().map(r -> r.get("reviewId")).toList());
            filter.setOverdue(null);
            var rows = query.reviews(filter).getList();
            assertEquals(List.of(newer.reviewId(), older.reviewId()), rows.stream().map(r -> r.get("reviewId")).toList());
            assertEquals(tomorrow.toString(), rows.get(1).get("asOfDate"));
            assertEquals(0, rows.get(1).get("latePendingCount"));
            assertEquals(1, rows.get(1).get("pastExpectedCount"));
            assertEquals(today, rows.get(1).get("nextExpectedDate"));
            assertEquals(2, rows.get(0).get("latePendingCount"));
            assertEquals(0, rows.get(0).get("pastExpectedCount"));
            assertNull(rows.get(0).get("nextExpectedDate"));

            filter.setPageSize(1);
            assertEquals(newer.reviewId(), query.details(filter).getList().get(0).get("reviewId"));
            filter.setPageNo(2);
            assertEquals(older.reviewId(), query.reviews(filter).getList().get(0).get("reviewId"));
            filter.setSentDateAsc(true);
            assertEquals(newer.reviewId(), query.reviews(filter).getList().get(0).get("reviewId"));
            filter.setSentDateAsc(false);
            // Excel 及普通报告列表保持发送日期倒序，同日按 ID 倒序。
            assertEquals(newer.reviewId(), query.exportData(filter).reports().get(0).get("reviewId"));
            filter.setPageNo(1);
            assertEquals(newer.reviewId(), query.reviews(filter).getList().get(0).get("reviewId"));
            filter.setKind("FINDING").setOverdueType("DEFERRING");
            var plan = query.details(filter).getList().get(0);
            assertEquals(older.reviewId(), plan.get("reviewId"));
            assertEquals(true, plan.get("expectedDatePassed"));
            assertEquals(false, plan.get("findingOverdue"));
            var totals = (Map<?, ?>) query.summary(new QualityQueryReqVO().setBaseId("24BAS00010")
                    .setStartDate(sent).setEndDate(sent)).get("totals");
            assertEquals(2L, totals.get("openReportCount"));
            assertEquals(1L, totals.get("deferringReportCount"));
            assertEquals(1L, totals.get("pastExpectedReportCount"));
            filter.setKind("REPORT").setOverdueType(null).setReplyScope("PAST_EXPECTED");
            assertEquals(List.of(older.reviewId()), query.details(filter).getList().stream()
                    .map(r -> r.get("reviewId")).toList());
            assertEquals(1L, query.reviews(filter).getTotal());
            assertEquals(older.reviewId(), query.exportData(filter).reports().get(0).get("reviewId"));
            var archive = new QualityArchiveReqVO();
            archive.setBaseId("24BAS00010").setReplyScope("PAST_EXPECTED").setStartDate(sent).setEndDate(sent);
            assertEquals(List.of(older.reviewId()), query.archive(archive).items().stream()
                    .map(QualityQuery.ArchiveItem::reviewId).toList());
            filter.setKind("FINDING").setMode("FINDINGS").setSheets("findings");
            assertEquals(1L, query.details(filter).getTotal());
            filter.setReplyScope(null).setOverdueType("PAST_EXPECTED");
            assertEquals(1L, query.details(filter).getTotal());
            assertEquals(1, query.exportData(filter).findings().size());
            filter.setSelectedFindings(List.of(plan.get("versionId") + ":" + plan.get("findingNo")));
            assertEquals(1, query.exportData(filter).findings().size());
            assertThrows(ServiceException.class, () -> query.exportData(filter.setOverdueType("ANSWERED")));
            filter.setSelectedFindings(null);
            assertEquals(1L, query.details(filter).getTotal());
            assertEquals(3L, query.details(filter.setOverdueType("OPEN")).getTotal());
            doReturn(5L).when(access).actor();
            assertEquals(older.reviewId(), query.replies(filter.setOverdueType(null).setReplyScope("PAST_EXPECTED"))
                    .getList().get(0).get("reviewId"));
            doReturn(1L).when(access).actor();
        }
    }

    private void verifyReplyTableCache(QualityReviewController controller, Result report,
                                    QualityReviewWordRenderer renderer, OfficeConverter converter) throws Exception {
        // 相同版本的回复表不随日期变化。旧分表规则的缓存则必须失效一次。
        controller.archiveFile(report.reviewId(), report.versionId(), "pdf", report.reportNo());
        assertEquals(2, db.update("UPDATE quality_review_file SET create_time='2020-02-10 23:59:59' WHERE version_id=?",
                report.versionId()));
        clearInvocations(renderer, converter);
        controller.archiveFile(report.reviewId(), report.versionId(), "pdf", report.reportNo());
        verifyNoInteractions(renderer, converter);
        assertEquals(2, db.update("UPDATE quality_review_file SET relative_path=replace(relative_path,'render-v2/','') WHERE version_id=?",
                report.versionId()));
        for (int i = 0; i < 2; i++) {
            controller.archiveFile(report.reviewId(), report.versionId(), "pdf", report.reportNo());
        }
        verify(renderer).render(any(), any(), eq(report.reportNo()));
        verify(converter).toPdf(any(byte[].class), eq("docx"));
    }

    private void verifyPlannedReplyAndConclusionNotice(QualityQuery query, ApplicationEventPublisher publisher) {
        doReturn(1L).when(access).actor();
        var empty = form(42L, "2026-11-05");
        var findings = form(42L, "2026-11-05", "DTS", "REPORT");
        var initial = create(empty);
        clearInvocations(publisher);
        var revised = write("update-confirmed", cmd(initial, findings));
        verify(publisher).publishEvent(new QualityReplyReminderEvent(
                1L, revised.reviewId(), findings.baseId(), revised.reportNo(), ON_TIME_DUE, 2, List.of(1L)));

        // 同一次提交中如期回复第一条并提前登记第二条。此时未到期，不能计入逾期。
        var first = findings.findings().get(0).findingKey();
        var second = findings.findings().get(1).findingKey();
        var expected = LocalDate.parse(ON_TIME_DUE).plusDays(2).toString();
        var mixed = tx.execute(st -> service.answer(new Answer(revised.reviewId(), revised.lockVersion(), List.of(
                new FindingReply(first, "已核实"), new FindingReply(second, null, expected, "等待复测")))));
        var filter = new QualityQueryReqVO().setReportNo(revised.reportNo()).setDeferred(true);
        var row = query.replies(filter).getList().get(0);
        assertEquals("部分回复", row.get("replyStatus"));
        assertEquals(1, row.get("deferredCount"));
        assertEquals(0, row.get("latePendingCount"));
        assertEquals(expected, row.get("nextExpectedDate"));
        var active = new QualityQueryReqVO().setReportNo(revised.reportNo()).setReplyScope("DEFERRING");
        assertEquals(1L, query.replies(active).getTotal());
        assertEquals(1L, query.reviews(active).getTotal());
        assertEquals(0L, query.reviews(active.setReplyScope("PAST_EXPECTED")).getTotal());
        var answered = tx.execute(st -> service.answer(new Answer(mixed.reviewId(), mixed.lockVersion(),
                List.of(new FindingReply(second, "复测完成")))));
        var reply = service.replyDetail(answered.reviewId()).version().snapshot().form().findings().get(1);
        assertEquals(expected, reply.expectedDate());
        assertEquals("等待复测", reply.overdueReason());
        assertEquals("已回复", query.replies(filter).getList().get(0).get("replyStatus"));
        assertEquals(0L, query.replies(active.setReplyScope("DEFERRING")).getTotal());
        assertEquals(0L, query.reviews(active.setReplyScope("OPEN")).getTotal());
        assertEquals(1L, query.reviews(active.setReplyScope("DEFERRED")).getTotal());
        verifyNoMoreInteractions(publisher);

        var removed = write("update-confirmed", cmd(answered, empty));
        verify(publisher).publishEvent(new QualityNoFindingNoticeEvent(
                1L, removed.reviewId(), empty.baseId(), removed.reportNo(), 1L, "模拟人员2", empty.reviewDate(), empty.items()));
        verifyNoMoreInteractions(publisher);
    }

    private void verifyLateAfterReply(QualityQuery query, Result report, UUID key) {
        insertLegacyRevision(report);
        String today = ReviewForm.today().toString();
        doReturn(5L).when(access).actor();
        var answer = new FindingReply(key, "按时核对");
        assertThrows(ServiceException.class, () -> tx.execute(st -> service.answer(new Answer(report.reviewId(),
                report.lockVersion(), List.of(new FindingReply(key, answer.reply(), today, "提前登记不能选当天截止日"))))));
        var sent = tx.execute(st -> service.answer(new Answer(report.reviewId(), report.lockVersion(), List.of(answer))));
        var before = service.replyDetail(report.reviewId());
        assertFalse(before.getFindingTimings().get(key).overdue());
        var original = before.version().snapshot().form().findings().get(0);

        doReturn(1L).when(access).actor();
        assertThrows(ServiceException.class, () -> tx.execute(st -> service.allowNormalReply(
                new AllowNormalReply(report.reviewId(), sent.lockVersion(), key, "线下补交"))));
        doReturn(6L).when(access).actor();
        String next = ReviewForm.today().plusDays(1).toString();
        var planned = tx.execute(st -> service.answer(new Answer(report.reviewId(), sent.lockVersion(),
                List.of(new FindingReply(key, answer.reply(), next, "待核实")))));
        var filter = new QualityQueryReqVO().setReportNo(report.reportNo()).setDeferred(true);
        var row = query.replies(filter).getList().get(0);
        assertEquals(1, row.get("deferredCount"));
        assertEquals(0, row.get("deferredPendingCount"));
        assertEquals(false, row.get("overdue"));
        doReturn(1L).when(access).actor();
        var date = LocalDate.parse(before.version().snapshot().form().sentDate());
        var details = new QualityQueryReqVO().setBaseId(before.version().snapshot().baseId())
                .setStartDate(date).setEndDate(date).setMode("FINDINGS").setSheets("findings").setOverdueType("DEFERRED");
        var deferred = query.details(details).getList().stream().filter(r -> report.reviewId().equals(r.get("reviewId"))).toList();
        assertEquals(1, deferred.size());
        assertEquals(false, deferred.get(0).get("findingOverdue"));
        assertEquals(next, deferred.get(0).get("expectedDate"));
        assertEquals("待核实", deferred.get(0).get("overdueReason"));
        assertEquals(deferred.size(), query.exportData(details).findings().stream()
                .filter(r -> report.reviewId().equals(r.get("reviewId"))).count());
        assertThrows(ServiceException.class, () -> tx.execute(st -> service.allowNormalReply(
                new AllowNormalReply(report.reviewId(), planned.lockVersion(), key, "线下补交"))));
        doReturn(6L).when(access).actor();
        var filled = service.replyDetail(report.reviewId()).version().snapshot().form();
        var corrected = filled.findings().get(0);
        assertEquals(0, query.replies(filter).getList().get(0).get("missingDelayCount"));
        assertEquals(original.replyAuthorId(), corrected.replyAuthorId());
        assertEquals(original.answeredAt(), corrected.answeredAt());
        assertEquals(original.firstAnsweredAt(), corrected.firstAnsweredAt());
        assertEquals(before.version().snapshot().form().response(), filled.response());
        assertEquals("待核实", corrected.overdueReason());
    }

    private void verifyReleaseOfRegisteredPlan(QualityQuery query, Result scheduled, UUID firstKey,
                                               UUID secondKey, QualityQueryReqVO lateFindings) {
        tx.executeWithoutResult(st -> {
            st.setRollbackOnly();
            var released = service.allowNormalReply(new AllowNormalReply(scheduled.reviewId(), scheduled.lockVersion(), firstKey, "计划取消"));
            var current = service.detail(scheduled.reviewId(), null, null);
            assertTrue(current.getFindingTimings().get(firstKey).normalReplyAllowed());
            assertTrue(current.getFindingTimings().get(secondKey).overdue());
            assertFalse(current.version().snapshot().form().findings().get(0).deferred());
            var original = service.detail(scheduled.reviewId(), scheduled.versionId(), null);
            assertTrue(original.version().snapshot().form().findings().get(0).deferred());
            assertEquals(0L, query.reviews(new QualityQueryReqVO().setBaseId("24BAS00010").setDeferred(true)).getTotal());
            assertEquals(1L, query.details(lateFindings).getTotal());
            doReturn(5L).when(access).actor();
            assertThrows(ServiceException.class, () -> service.answer(new Answer(scheduled.reviewId(),
                    scheduled.lockVersion(), List.of(new FindingReply(firstKey, "过期页面")))));
            var answered = service.answer(new Answer(scheduled.reviewId(), released.lockVersion(),
                    List.of(new FindingReply(firstKey, "正常提交"))));
            var result = service.replyDetail(answered.reviewId());
            assertFalse(result.getFindingTimings().get(firstKey).missingDelay());
            assertFalse(result.version().snapshot().form().response().submitted());
            doReturn(1L).when(access).actor();
        });
    }

    private Result verifyNormalReplyPermission(QualityQuery query, Result report, UUID key, QualityQueryReqVO filter) {
        var normal = new AllowNormalReply(report.reviewId(), report.lockVersion(), key, "线下已按时交付");
        doReturn(6L).when(access).actor();
        doReturn(false).when(access).can("review:adjust-overdue");
        assertThrows(AccessDeniedException.class, () -> tx.execute(st -> service.allowNormalReply(normal)));
        doReturn(true).when(access).can("review:adjust-overdue");
        doReturn(false).when(access).all("review");
        // 指定回复人即使有按钮，也不能绕过当前报告的数据范围。
        assertThrows(AccessDeniedException.class, () -> tx.execute(st -> service.allowNormalReply(normal)));
        doReturn(1L).when(access).actor();
        assertThrows(ServiceException.class, () -> tx.execute(st -> service.allowNormalReply(
                new AllowNormalReply(report.reviewId(), report.lockVersion(), key, " "))));
        tx.executeWithoutResult(st -> {
            st.setRollbackOnly();
            var changed = service.allowNormalReply(normal);
            assertThrows(ServiceException.class, () -> service.allowNormalReply(normal));
            var detail = service.detail(report.reviewId(), null, null);
            assertFalse(detail.getFindingTimings().get(key).overdue());
            assertTrue(detail.getFindingTimings().get(key).normalReplyAllowed());
            assertFalse(detail.version().snapshot().form().response().submitted());
            assertTrue(service.detail(report.reviewId(), report.versionId(), null).getFindingTimings().get(key).overdue());
            assertTrue(service.diff(report.reviewId(), changed.versionId()).stream()
                    .anyMatch(c -> c.field().equals("允许改为正常回复") && "是".equals(c.after())));
            filter.setOverdue(null).setOverdueType("OPEN").setPageSize(20);
            assertEquals(1L, query.details(filter).getList().stream()
                    .filter(row -> Boolean.TRUE.equals(row.get("normalReplyAllowed"))).count());
            filter.setOverdueType("PENDING");
            assertEquals(1L, query.details(filter).getTotal());
            assertEquals(1, query.exportData(filter).findings().size());
        });
        assertEquals(2L, query.details(filter).getTotal());
        assertEquals(2, query.exportData(filter).findings().size());
        filter.setOverdueType(null).setOverdue(true);
        return report;
    }

    private void verifyOverdueFindings(QualityQuery query, QualityQueryReqVO filter, long versionId) throws Exception {
        // 同一份报告的第 1 条已登记延期，第 2 条才是逾期未回复。明细、勾选和导出都按行判断。
        filter.setOverdue(null);
        var totals = (Map<?, ?>) query.summary(filter).get("totals");
        assertEquals(2L, totals.get("reportCount"));
        assertEquals(1L, totals.get("overdueCount"));
        assertEquals(2L, totals.get("openReportCount"));
        assertEquals(1L, totals.get("deferringReportCount"));
        assertEquals(0L, totals.get("pastExpectedReportCount"));
        assertEquals(0L, query.details(filter.setOverdueType("PAST_EXPECTED")).getTotal());
        filter.setOverdueType(null);
        var all = query.details(filter);
        assertEquals(4L, all.getTotal());
        for (var line : all.getList()) {
            assertEquals(Objects.equals(versionId, line.get("versionId")) && Objects.equals(2, line.get("findingNo")),
                    line.get("findingOverdue"));
            assertEquals(ReviewForm.today().toString(), line.get("asOfDate"));
        }

        filter.setOverdueType("ALL");
        assertEquals(1L, query.details(filter).getTotal());
        filter.setOverdueType("REPLIED");
        assertThrows(ServiceException.class, () -> query.details(filter));
        filter.setOverdueType("DEFERRING");
        var plans = query.details(filter).getList();
        assertEquals(1, plans.size());
        assertEquals("待补充记录", plans.get(0).get("overdueReason"));
        assertEquals(false, plans.get(0).get("findingOverdue"));
        assertNull(plans.get(0).get("firstAnsweredAt"));
        assertEquals(1, query.exportData(filter).findings().size());
        filter.setOverdueType("PENDING");
        assertEquals(2, query.details(filter).getList().get(0).get("findingNo"));
        filter.setOverdueType(null);
        filter.setOverdue(true);
        filter.setKind("REPORT");
        var reports = query.details(filter);
        assertEquals(totals.get("overdueCount"), reports.getTotal());
        var report = reports.getList().get(0);
        assertEquals(versionId, report.get("versionId"));
        assertEquals("2020-02-10", report.get("dueDate"));
        assertEquals(0, report.get("repliedCount"));
        assertEquals(2, report.get("findingCount"));
        assertEquals(1, report.get("latePendingCount"));
        assertEquals(0, report.get("pastExpectedCount"));
        assertEquals(ReviewForm.today().toString(), report.get("nextExpectedDate"));
        assertEquals(1, report.get("deferredPendingCount"));
        assertEquals(0, report.get("missingDelayCount"));

        filter.setKind("FINDING");
        filter.setPageSize(1);
        var outstanding = query.details(filter);
        assertEquals(1L, outstanding.getTotal());
        assertEquals(versionId, outstanding.getList().get(0).get("versionId"));
        assertEquals(2, outstanding.getList().get(0).get("findingNo"));
        filter.setPageNo(2);
        assertTrue(query.details(filter).getList().isEmpty());
        filter.setPageNo(1);
        assertEquals(List.of(2), query.exportData(filter).findings().stream().map(row -> row.get("findingNo")).toList());
        filter.setSelectedFindings(List.of(versionId + ":2"));
        var exporter = new QualityStatisticsExcelExporter(query, access);
        var file = exporter.export(filter);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            var sheet = workbook.getSheet("发现项明细");
            assertTrue(sheet.getRow(0).getCell(0).getStringCellValue().contains("仅逾期未回复"));
            assertEquals(3, sheet.getPhysicalNumberOfRows());
            assertEquals(2, sheet.getRow(2).getCell(9).getNumericCellValue());
            assertEquals("是", sheet.getRow(2).getCell(17).getStringCellValue());
        }
        filter.setSelectedFindings(List.of(versionId + ":1"));
        assertThrows(ServiceException.class, () -> query.exportData(filter));
        filter.setOverdue(null).setOverdueType("DEFERRING");
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(exporter.export(filter)))) {
            var sheet = workbook.getSheet("发现项明细");
            assertTrue(sheet.getRow(0).getCell(0).getStringCellValue().contains("已延期，待回复"));
            assertEquals(3, sheet.getPhysicalNumberOfRows());
            assertEquals(1, sheet.getRow(2).getCell(9).getNumericCellValue());
            assertEquals("否", sheet.getRow(2).getCell(17).getStringCellValue());
            assertEquals("待补充记录", sheet.getRow(2).getCell(19).getStringCellValue());
        }
        filter.setSelectedFindings(null).setOverdueType(null).setOverdue(true);
    }

    private void verifyReviewAnswers(QualityQuery query, MockMvc api) throws Exception {
        // 三份报告中只有记录本报告实际填了三题，答案依次为否、是、否。
        var filter = new QualityQueryReqVO().setStartDate(LocalDate.of(2026, 11, 1))
                .setEndDate(LocalDate.of(2026, 11, 30)).setSubmittedOnTime(AnswerFilter.NO)
                .setReviewedOnTime(AnswerFilter.YES).setPagesMatch(AnswerFilter.NO);
        for (String kind : List.of("REPORT", "WITH_FINDING", "PROJECT", "FINDING")) {
            var page = query.details(filter.setKind(kind));
            assertEquals(1L, page.getTotal(), kind);
            assertEquals("24BAS0002", page.getList().get(0).get("baseId"), kind);
        }
        var full = query.exportData(filter);
        assertEquals(1, full.reports().size());
        assertEquals(1, full.findings().size());
        assertEquals(1L, ((Map<?, ?>) full.summary().get("totals")).get("reportCount"));
        var first = full.findings().get(0);
        String key = first.get("versionId") + ":" + first.get("findingNo");
        var bytes = api.perform(MockMvcRequestBuilders.post("/quality/statistics/export")
                        .contentType("application/json").content("""
                        {"startDate":"2026-11-01","endDate":"2026-11-30","mode":"FINDINGS",
                         "submittedOnTime":"NO","reviewedOnTime":"YES","pagesMatch":"NO",
                         "selectedFindings":["%s"],"sheets":"monthly,findings"}
                        """.formatted(key)))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            String scope = book.getSheetAt(0).getRow(0).getCell(6).getStringCellValue();
            assertTrue(scope.contains("记录 7 个工作日内提交 否") && scope.contains("QC 15 个工作日内审核 是")
                    && scope.contains("打印页数匹配 否"));
            assertEquals(3, book.getSheet("发现项明细").getPhysicalNumberOfRows());
        }
        assertEquals(0L, query.details(filter.setPagesMatch(AnswerFilter.YES)).getTotal());
        assertEquals(0L, query.details(filter.setPagesMatch(null).setReviewedOnTime(AnswerFilter.NO)).getTotal());
        assertEquals(0L, query.details(filter.setReviewedOnTime(null).setSubmittedOnTime(AnswerFilter.YES)).getTotal());
        assertThrows(ServiceException.class, () -> query.exportData(filter.setMode("FINDINGS")
                .setSheets("findings").setSelectedFindings(List.of(key))));
        api.perform(MockMvcRequestBuilders.get("/quality/statistics/summary")
                        .param("startDate","2026-11-01").param("endDate","2026-11-30")
                        .param("submittedOnTime","EMPTY").param("pagesMatch","EMPTY"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.totals.reportCount").value(2))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.totals.findingCount").value(4));
    }

    private static void verifyStatisticsAndPaging(QualityQuery query, QualityQueryReqVO source) {
        var f = new QualityQueryReqVO();
        f.setStartDate(source.getStartDate());
        f.setEndDate(source.getEndDate());
        f.setMode("FINDINGS").setSheets("findings");
        var all = query.exportData(f).findings();
        f.setPageSize(2);
        for (int page = 1; page <= 4; page++) {
            f.setPageNo(page);
            var result = query.details(f);
            assertEquals(all.size(), result.getTotal());
            int from = Math.min(all.size(), (page - 1) * f.getPageSize());
            assertEquals(Math.min(2, all.size() - from), result.getList().size());
            for (int i = 0; i < result.getList().size(); i++) {
                for (String key : List.of("versionId", "findingNo", "content", "reply", "description")) {
                    assertEquals(all.get(from + i).get(key), result.getList().get(i).get(key));
                }
            }
        }
        // 同一项目两份报告。按项目总数为 2，按报告总数为 3，翻过末页仍应返回正确总数。
        f.setPageSize(1);
        f.setKind("PROJECT");
        f.setPageNo(1);
        var firstProject = query.details(f);
        assertEquals(2L, firstProject.getTotal());
        assertEquals(1, firstProject.getList().size());
        f.setPageNo(2);
        var secondProject = query.details(f);
        assertEquals(2L, secondProject.getTotal());
        assertNotEquals(firstProject.getList().get(0).get("baseId"), secondProject.getList().get(0).get("baseId"));
        f.setPageNo(3);
        assertTrue(query.details(f).getList().isEmpty());
        assertEquals(2L, query.details(f).getTotal());
        f.setKind("REPORT");
        assertEquals(3L, query.details(f).getTotal());
        assertEquals(1, query.details(f).getList().size());
        f.setPageNo(4);
        assertTrue(query.reviews(f).getList().isEmpty());
        assertEquals(3L, query.reviews(f).getTotal());
        f.setPageNo(1);
        f.setPageSize(2);
        f.setKind("WITH_FINDING");
        assertEquals(2L, query.details(f).getTotal());
        assertTrue(query.details(f).getList().stream().allMatch(row -> (int)row.get("findingCount") > 0));
        f.setKind("FINDING");
        for (String special : List.of("%", "_", "\\")) {
            f.setKeyword(special);
            f.setReportNo(special);
            assertEquals(0, query.details(f).getTotal());
            assertEquals(0, query.reviews(f).getTotal());
            assertTrue(query.exportData(f).findings().isEmpty());
        }
        f.setKeyword(null);
        f.setReportNo(null);
        f.setStartDate(f.getStartDate().minusDays(1));
        for (String group : List.of("PLATFORM_PROJECT","SD","QC","MONTH","PROJECT")) {
            f.setGroupBy(group);
            f.setIncludeTrend(true);
            var withTrend = query.summary(f);
            var totals = (Map<?,?>) withTrend.get("totals");
            assertEquals(3L, totals.get("reportCount"));
            assertEquals(2L, totals.get("projectCount"));
            assertEquals(all.size(), ((Number)totals.get("findingCount")).intValue());
            var trend = (List<?>)withTrend.get("trend");
            assertEquals(2, trend.size());
            assertEquals(3L, ((Map<?,?>)trend.get(1)).get("reportCount"));
            f.setIncludeTrend(false);
            var withoutTrend = query.summary(f);
            assertFalse(withoutTrend.containsKey("trend"));
            assertEquals(totals, withoutTrend.get("totals"));
            assertEquals(withTrend.get("groups"), withoutTrend.get("groups"));
        }
        f.setBaseId("MISSING-PROJECT");
        assertEquals(0L, ((Map<?,?>)query.summary(f).get("totals")).get("reportCount"));
        assertTrue(((List<?>)query.summary(f).get("groups")).isEmpty());
        f.setGroupBy(null);
        assertThrows(ServiceException.class, () -> query.summary(f));
    }

    private void checkArchive(Path root, QualityQuery query, QualityReviewController controller, Result ready,
                              Result pending, QualityReviewWordRenderer renderer, OfficeConverter pdf) throws Exception {
        var filter = new QualityArchiveReqVO();
        filter.setPageSize(1);
        var result = query.archive(filter);
        assertEquals(0, result.skipped());
        assertEquals(2, result.incomplete());
        assertEquals(3, result.items().size());
        var item = result.items().stream().filter(i -> i.reviewId() == ready.reviewId()).findFirst().orElseThrow();
        assertEquals(ready.versionId(), item.versionId());
        assertEquals(List.of("1","2026年","免疫","24BAS0001"), item.directory());
        assertEquals("24BAS0001-QC-P002-V1",item.filename());
        filter.setReviewIds(List.of());
        assertThrows(RuntimeException.class, () -> query.archive(filter));
        filter.setReviewIds(List.of(ready.reviewId()));
        filter.setPlatformCode("FLOW");
        assertTrue(query.archive(filter).items().isEmpty());
        filter.setPlatformCode(null);
        assertEquals(0,query.archive(filter).skipped());
        doReturn(false).when(access).can("review:archive");
        assertThrows(AccessDeniedException.class, () -> query.archive(filter));
        assertThrows(AccessDeniedException.class, () -> controller.archiveFile(ready.reviewId(), ready.versionId(), "pdf", ready.reportNo()));
        doReturn(true).when(access).can("review:archive");
        doReturn(9L).when(access).actor();
        assertTrue(query.archive(filter).items().isEmpty());
        assertThrows(AccessDeniedException.class, () -> controller.archiveFile(ready.reviewId(), ready.versionId(), "pdf", ready.reportNo()));
        doReturn(1L).when(access).actor();
        assertThrows(RuntimeException.class, () -> controller.archiveFile(ready.reviewId(), pending.versionId(), "pdf", ready.reportNo()));
        assertThrows(RuntimeException.class, () -> controller.download(ready.reviewId(),null,2,"docx", ready.reportNo()));
        Path dir=root.resolve("render-v2/1/2026年/免疫/24BAS0001");
        Path word=dir.resolve(item.filename()+".docx"), file=dir.resolve(item.filename()+".pdf");
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(file) && System.nanoTime()<deadline) Thread.sleep(20);
        assertTrue(Files.exists(file) && Files.exists(word));
        var bytes = controller.archiveFile(ready.reviewId(),ready.versionId(),"pdf", ready.reportNo()).getBody();
        assertArrayEquals("%PDF-test".getBytes(),bytes);
        assertArrayEquals(Files.readAllBytes(word), controller.download(ready.reviewId(),null,1,"docx", ready.reportNo()).getBody());
        verify(renderer,times(1)).render(any(),any(),any());
        verify(pdf,times(1)).toPdf(any(byte[].class),eq("docx"));
        Files.writeString(file,"%PDF-bad!");
        assertArrayEquals(bytes,controller.archiveFile(ready.reviewId(),ready.versionId(),"pdf", ready.reportNo()).getBody());
        assertArrayEquals(bytes,Files.readAllBytes(file));
        verify(pdf,times(2)).toPdf(any(byte[].class),eq("docx"));
        verify(renderer,times(1)).render(any(),any(),any());
        Files.delete(file);
        var clients = Executors.newFixedThreadPool(3);
        try {
            Callable<byte[]> get = () -> {
                TenantContextHolder.setTenantId(1L);
                try { return controller.archiveFile(ready.reviewId(), ready.versionId(), "pdf", ready.reportNo()).getBody(); }
                finally { TenantContextHolder.clear(); }
            };
            for (var call : clients.invokeAll(List.of(get, get, get))) assertArrayEquals(bytes, call.get());
        } finally {
            clients.shutdownNow();
        }
        verify(pdf,times(3)).toPdf(any(byte[].class),eq("docx"));
        Files.delete(word);
        assertNotNull(controller.archiveFile(ready.reviewId(),ready.versionId(),"docx", ready.reportNo()).getBody());
        assertTrue(Files.exists(word));
        verify(renderer,times(2)).render(any(),any(),any());
        assertEquals(2, db.queryForObject("SELECT count(*) FROM quality_review_file",Integer.class));
        filter.setReplyStatus("待回复");
        filter.setReviewIds(List.of(pending.reviewId()));
        var waiting = query.archive(filter);
        assertEquals(1, waiting.incomplete());
        assertEquals(pending.versionId(), waiting.items().get(0).versionId());
        assertNotNull(controller.archiveFile(pending.reviewId(),pending.versionId(),"docx", pending.reportNo()).getBody());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM quality_review_file WHERE version_id=?",
                Integer.class,pending.versionId()));
    }
}
