package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationDetailsVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationHandleReqVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationPageReqVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasStudyTypeRespVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationChangeDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationChangeMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasDesignationTemplateMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasCounterMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.ProjectMethodRequestMapper;
import cn.iocoder.yudao.module.system.api.notify.NotifyMessageSendApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.time.ZoneId;
import java.util.UUID;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BasApplicationServiceTest {
    private static final UUID ID = UUID.randomUUID();
    private static final long TENANT = 124, APPLICANT = 10, COORDINATOR = 20;
    private final BasApplicationMapper applications = mock(BasApplicationMapper.class);
    private final BasApplicationChangeMapper changes = mock(BasApplicationChangeMapper.class);
    private final BasCounterMapper counters = mock(BasCounterMapper.class);
    private final ProjectMethodUsers users = mock(ProjectMethodUsers.class);
    private final OfficeConverter converter = mock(OfficeConverter.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final BasApplicationService service = new BasApplicationService(converter, applications, changes,
            counters, mock(ProjectMethodRequestMapper.class), users,
            mock(NotifyMessageSendApi.class), events, new BasDesignationTemplateService(mock(BasDesignationTemplateMapper.class), users));
    private final BasApplicationDO row = new BasApplicationDO();

    @BeforeEach
    void setUp() throws IOException {
        row.setId(ID.toString());
        row.setTenantId(TENANT);
        row.setApplicantId(APPLICANT);
        row.setDocumentNo(1L);
        row.setBasNo("26BAS0001");
        row.setRevision(1);
        row.setDesignationVersion(1);
        row.setDetails(JsonUtils.toJsonString(details("SA", "OLD-01", false)));
        when(applications.selectApplication(TENANT, ID.toString())).thenReturn(row);
        when(applications.updateApplication(row, 1)).thenReturn(1);
        when(users.canCoordinate(COORDINATOR)).thenReturn(true);
        when(converter.toPdf(any(byte[].class), eq("docx"))).thenReturn(new byte[0]);
    }

    @ParameterizedTest
    @CsvSource({"SA,SA,NEW-02", "MV,MV,NA", "MV,SA,NEW-02", "SA,MV,NA"})
    void sponsorChangeRequiresApprovalAndRefreshesDesignation(String from, String to, String expected)
            throws IOException {
        row.setDetails(JsonUtils.toJsonString(details(from, "OLD-01", false)));
        String before = row.getDetails();
        var change = submitChange(details(to, "NEW-02", false));
        assertEquals("PENDING", change.getDecision());
        assertTrue(change.getRegenerate());
        assertTrue(change.getNotifyCoordinator());
        String fields = from.equals(to) ? "申办方项目号" : "项目类型、申办方项目号";
        verify(events).publishEvent(new BasMailNotificationService.ChangeNotice(
                TENANT, 1, "26BAS0001", fields + "变更待审批"));
        assertEquals(before, row.getDetails());
        verify(applications, never()).updateApplication(any(), anyInt());
        assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, "pdf", "测试批注乙"));
        verifyNoInteractions(converter);

        handle("APPROVE", null);
        assertEquals("APPLIED", change.getDecision());
        assertEquals(2, row.getDesignationVersion());
        assertEquals(change.getAfterDetails(), row.getDetails());
        assertEquals(row.getDetails(), row.getDesignationDetails());
        assertEquals("26BAS0001", row.getBasNo());
        assertDesignation(expected);
    }

    @Test
    void rejectionKeepsBothOriginalNumbersAndVersion() throws IOException {
        var change = submitChange(details("SA", "NEW-02", true));
        assertEquals("26BAS0001-Blind", change.getAfterNo());
        assertThrows(ServiceException.class, () -> handle("REJECT", ""));
        handle("REJECT", "请核对编号");
        assertEquals("REJECTED", change.getDecision());
        verify(applications, never()).updateApplication(any(), anyInt());
        assertEquals(change.getBeforeDetails(), row.getDetails());
        assertEquals("26BAS0001", row.getBasNo());
        assertEquals(1, row.getDesignationVersion());
        assertDesignation("OLD-01");
    }

    @Test
    void downloadUsesEffectiveSponsorEvenWhenLegacySnapshotIsStale() throws IOException {
        row.setDesignationDetails(JsonUtils.toJsonString(details("SA", "STALE-00", false)));
        assertDesignation("OLD-01");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " NA ", "na"})
    void invalidSaNumberCannotBeSubmittedForApproval(String sponsorNo) {
        assertThrows(ServiceException.class, () ->
                service.change(TENANT, APPLICANT, ID, 1, details("SA", sponsorNo, false)));
        verifyNoInteractions(changes, events);
    }

    @Test
    void onlyChangingBlindStatusStillNeedsApproval() {
        var change = submitChange(details("SA", "OLD-01", true));
        assertEquals("PENDING", change.getDecision());
        assertEquals("26BAS0001", row.getBasNo());
        handle("APPROVE", null);
        assertEquals("26BAS0001-Blind", row.getBasNo());
    }

    @Test
    void removedAcknowledgementCannotCompleteAPendingRequest() {
        var change = submitChange(details("SA", "NEW-02", false));
        assertThrows(ServiceException.class, () -> handle("ACK", null));
        assertEquals("PENDING", change.getDecision());
        assertNull(change.getHandledAt());
        verify(changes, never()).handleChange(any());
    }

    @ParameterizedTest
    @CsvSource({"SA,MV,NA", "MV,SA,OLD-01"})
    void typeOnlyRequiresApproval(String from, String to, String expected) throws IOException {
        row.setDetails(JsonUtils.toJsonString(details(from, "OLD-01", false)));
        var change = submitChange(details(to, "OLD-01", false));
        assertEquals("PENDING", change.getDecision());
        assertEquals(change.getBeforeDetails(), row.getDetails());
        handle("APPROVE", null);
        assertEquals(2, row.getDesignationVersion());
        assertDesignation(expected);
    }

    @ParameterizedTest
    @CsvSource({"新负责人,APPROVE,false", "测试负责人,APPROVE,false", "新负责人,REJECT,false", "新负责人,APPROVE,true"})
    void singleDirectorChangeWaitsForDecision(String name, String action, boolean paddedNickname) {
        var user = new AdminUserRespDTO();
        user.setNickname(paddedNickname ? " " + name + " " : name);
        when(users.requireActive(TENANT, 31L)).thenReturn(user);
        var change = submitChange(new BasApplicationDetailsVO("C01", "宁波免疫平台", "FDA", "M01",
                "OLD-01", "SA", "申办方", "分析物", "测试项目", name, true, "S01", "血清", false, false, null, 31L));
        assertEquals("PENDING", change.getDecision());
        assertEquals(change.getBeforeDetails(), row.getDetails());
        verify(events).publishEvent(new BasMailNotificationService.ChangeNotice(
                TENANT, 1, "26BAS0001", "专题负责人变更待审批"));
        handle(action, "审批意见");
        boolean approved = "APPROVE".equals(action);
        assertEquals(approved ? change.getAfterDetails() : change.getBeforeDetails(), row.getDetails());
        assertEquals(approved ? 2 : 1, row.getDesignationVersion());
    }

    @ParameterizedTest
    @CsvSource({"SA,APPROVE", "MV,APPROVE", "SA,REJECT", "MV,REJECT"})
    void sponsorNameAloneRequiresApproval(String type, String action) throws IOException {
        row.setDetails(JsonUtils.toJsonString(details(type, "OLD-01", false)));
        var next = JsonUtils.parseObject(row.getDetails().replace("申办方", "新公司 & 研发"), BasApplicationDetailsVO.class);
        var change = submitChange(next);
        assertEquals("PENDING", change.getDecision());
        assertEquals(change.getBeforeDetails(), row.getDetails());
        verify(events).publishEvent(new BasMailNotificationService.ChangeNotice(
                TENANT, 1, "26BAS0001", "申办方变更待审批"));
        assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, "docx", "批注甲"));
        handle(action, "意见");
        var text = documentText(service.designation(TENANT, ID, "docx", "批注甲").content());
        boolean approve = action.equals("APPROVE");
        assertTrue(text.contains(approve ? "申办者:新公司&amp;研发" : "申办者:申办方"));
        assertTrue(text.contains("申办者项目号:" + (type.equals("SA") ? "OLD-01" : "NA") + "DesignatedStudyDirector"));
        assertEquals(approve ? 2 : 1, row.getDesignationVersion());
        assertEquals("26BAS0001", row.getBasNo());
    }

    @Test
    void onlyNingboRequiresTheSponsorName() throws IOException {
        row.setDetails(row.getDetails().replace("申办方", ""));
        assertTrue(service.options(TENANT).designationRequiresSponsor());
        assertFalse(service.options(123).designationRequiresSponsor());
        assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, "docx", "测试"));
        when(applications.selectApplication(123L, ID.toString())).thenReturn(row);
        assertNotNull(service.designation(123L, ID, "docx", "测试"));
    }

    @Test
    void ordinaryChangeIsAppliedWithoutApproval() {
        row.setDetails(row.getDetails().replace("C01", "C02"));
        var change = submitChange(details("SA", "OLD-01", false));
        assertEquals("APPLIED", change.getDecision());
        assertFalse(change.getNotifyCoordinator());
        assertEquals(1, row.getDesignationVersion());
        verifyNoInteractions(events);
        assertThrows(ServiceException.class, () -> handle("APPROVE", null));
        assertThrows(ServiceException.class, () -> handle("REJECT", "test"));
        verify(changes, never()).handleChange(any());
    }

    @Test
    void historicalNameSurvivesApprovalWithoutAnAccount() throws IOException {
        row.setDetails(JsonUtils.toJsonString(historicalDetails("原负责人", false)));
        var change = submitChange(historicalDetails("原负责人", true));
        assertEquals("PENDING", change.getDecision());
        handle("APPROVE", null);
        assertEquals(change.getAfterDetails(), row.getDetails());
        verify(users, never()).requireActive(anyLong(), anyLong());
        assertDesignation("OLD-01");
    }

    @ParameterizedTest
    @CsvSource({"123,宁波小分子平台,BAS,MS26BAS0007", "123,宁波免疫平台,BAS,26BAS0007",
            "123,生化免疫实验室,BAS,26BIL0007", "124,宁波小分子平台,BAS,MS26BAS0007",
            "124,宁波免疫平台,BAS,26BAS0007", "124,生化免疫实验室,BIL,26BIL0007"})
    void platformUsesTenantSeriesAndNumberFormat(long tenant, String name, String series, String expected) {
        assertTrue(service.options(tenant).platforms().contains(name));
        var rules = BasTenantRules.forTenant(tenant);
        var platform = rules.requirePlatform(name);
        assertEquals(series, platform.series());
        assertEquals(expected, platform.number(2026, 7));
        assertThrows(ServiceException.class, () -> rules.requirePlatform("未配置平台"));
    }

    @Test
    void newYearUsesNewCounterAndRetryKeepsPreviousNumber() {
        var director = new AdminUserRespDTO();
        director.setNickname("测试负责人");
        when(users.requireActive(TENANT, 30L)).thenReturn(director);
        var saved = new java.util.HashMap<String, BasApplicationDO>();
        when(applications.selectApplication(eq(TENANT), anyString())).thenAnswer(call -> saved.get(call.getArgument(1)));
        when(applications.insertApplication(any())).thenAnswer(call -> {
            BasApplicationDO application = call.getArgument(0);
            application.setDocumentNo((long) saved.size() + 1);
            application.setRevision(0);
            application.setDesignationVersion(1);
            saved.put(application.getId(), application);
            return 1;
        });
        when(counters.nextNumber(TENANT, 2027, "BAS")).thenReturn(9999);
        when(counters.nextNumber(TENANT, 2028, "BAS")).thenReturn(1, 2);
        var oldYear = Year.of(2027);
        var newYear = Year.of(2028);
        var zone = ZoneId.of("Asia/Shanghai");
        var input = details("SA", "S01", false);
        var previousId = UUID.randomUUID();
        try (var years = mockStatic(Year.class)) {
            years.when(() -> Year.now(zone)).thenReturn(oldYear, newYear);
            assertEquals("27BAS9999", service.submit(TENANT, APPLICANT, previousId, input).basNo());
            var first = service.submit(TENANT, APPLICANT, UUID.randomUUID(), input);
            assertEquals("28BAS0001", first.basNo());
            assertEquals("2", first.documentNo());
            assertEquals("27BAS9999", service.submit(TENANT, APPLICANT, previousId, input).basNo());
            assertEquals("28BAS0002", service.submit(TENANT, APPLICANT, UUID.randomUUID(), input).basNo());
        }
        verify(counters).nextNumber(TENANT, 2027, "BAS");
        verify(counters, times(2)).nextNumber(TENANT, 2028, "BAS");
    }

    @Test
    void exhaustedSeriesDoesNotInsertOrWrapAround() {
        var director = new AdminUserRespDTO();
        director.setNickname("测试负责人");
        when(users.requireActive(TENANT, 30L)).thenReturn(director);
        when(counters.nextNumber(eq(TENANT), anyInt(), eq("BAS"))).thenReturn(null);
        var error = assertThrows(ServiceException.class, () -> service.submit(TENANT, APPLICANT,
                UUID.randomUUID(), details("SA", "S01", false)));
        assertTrue(error.getMessage().contains("已用完"));
        verify(applications, never()).insertApplication(any());
    }

    @Test
    void studyTypesAreScopedToTheVisitedTenant() {
        var expected = java.util.List.of(new BasStudyTypeRespVO("SA", "样品分析", true),
                new BasStudyTypeRespVO("MV", "方法验证", false));
        assertEquals(expected, service.options(123).studyTypes());
        assertEquals(expected, service.options(124).studyTypes());
        assertThrows(ServiceException.class, () -> service.options(999));
    }

    @ParameterizedTest
    @ValueSource(longs = {123L, 124L})
    void unconfiguredTypesCannotBeSubmittedOrFiltered(long tenant) {
        var filter = new BasApplicationPageReqVO();
        filter.setStudyType("UNKNOWN");
        var invalid = details("UNKNOWN", "OLD-01", false);
        assertThrows(ServiceException.class, () -> service.submit(tenant, APPLICANT, ID, invalid));
        assertThrows(ServiceException.class, () -> service.change(tenant, APPLICANT, ID, 1, invalid));
        assertThrows(ServiceException.class, () -> service.page(tenant, filter));
        assertThrows(ServiceException.class, () -> service.export(tenant, filter));
        verifyNoInteractions(applications, changes);
    }

    @Test
    void incompleteHistoricalRecordsCannotGenerateInvalidDesignations() {
        for (var details : java.util.List.of(historicalDetails(null, false), details("SA", null, false),
                details("SA", "NA", false), details(null, "OLD-01", false))) {
            row.setDetails(JsonUtils.toJsonString(details));
            assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, "pdf", "测试批注乙"));
        }
        verifyNoInteractions(converter);
    }

    @Test
    void noFreeTextDirectorOnCreateOrChange() {
        var details = historicalDetails("手填姓名", false);
        assertThrows(ServiceException.class, () -> service.submit(TENANT, APPLICANT, UUID.randomUUID(), details));
        assertThrows(ServiceException.class, () -> service.change(TENANT, APPLICANT, ID, 1, details));
        row.setDetails(JsonUtils.toJsonString(historicalDetails("原负责人", false)));
        assertThrows(ServiceException.class, () -> service.change(TENANT, APPLICANT, ID, 1, details));
        verify(changes, never()).insertChange(any());
    }

    @Test
    void historicalApplicationWithNoOwnerOrTimeIsVisibleWithinItsTenant() {
        row.setApplicantId(null);
        row.setCreatedAt(null);
        var filter = new BasApplicationPageReqVO();
        when(applications.selectApplications(TENANT, filter, null, null)).thenReturn(java.util.List.of(row));
        when(applications.selectApplications(TENANT, filter, 0L, 20)).thenReturn(java.util.List.of(row));
        var info = service.get(TENANT, ID);
        assertNull(info.createdAt());
        assertNull(info.applicantId());
        assertNull(info.applicantName());
        assertEquals(info, service.page(TENANT, filter).getList().get(0));
        assertEquals(info, service.export(TENANT, filter).get(0));
        assertThrows(ServiceException.class, () -> service.get(123, ID));
        verifyNoInteractions(users);
    }

    @Test
    void missingPlatformCanBeFilledWithoutChangingNumberButCannotBeReplaced() {
        row.setApplicantId(81L);
        row.setBasNo("OLD-NUMBER");
        row.setDetails(row.getDetails().replace("宁波免疫平台", ""));
        var change = submitChange(details("SA", "OLD-01", false));
        assertEquals("APPLIED", change.getDecision());
        assertEquals("OLD-NUMBER", row.getBasNo());
        var other = JsonUtils.parseObject(row.getDetails().replace("宁波免疫平台", "宁波小分子平台"),
                BasApplicationDetailsVO.class);
        assertThrows(ServiceException.class, () -> service.change(TENANT, APPLICANT, ID, 1, other));
        verify(users, never()).canCoordinate(APPLICANT);
    }

    @Test
    void firstBlindEntryDoesNotRewriteHistoricalNumber() {
        row.setBasNo("OLD-NUMBER");
        row.setDetails(row.getDetails().replace("\"blind\":false", "\"blind\":null"));
        var change = submitChange(details("SA", "OLD-01", true));
        assertEquals("PENDING", change.getDecision());
        handle("APPROVE", null);
        assertEquals("OLD-NUMBER", row.getBasNo());
    }

    private static BasApplicationDetailsVO historicalDetails(String director, boolean blind) {
        return new BasApplicationDetailsVO(null, "宁波免疫平台", null, null, "OLD-01", "SA",
                "历史申办方", null, "历史项目", director, null, null, null, blind, null, null, null);
    }

    private BasApplicationChangeDO submitChange(BasApplicationDetailsVO details) {
        service.change(TENANT, APPLICANT, ID, 1, details);
        var captor = ArgumentCaptor.forClass(BasApplicationChangeDO.class);
        verify(changes).insertChange(captor.capture());
        var change = captor.getValue();
        when(changes.selectChange(TENANT, 1L)).thenReturn(change);
        // 模拟查询主表时由变更表计算的 pending_change。
        row.setPendingChange("PENDING".equals(change.getDecision()));
        when(changes.handleChange(change)).thenAnswer(call -> {
            row.setPendingChange("PENDING".equals(change.getDecision()));
            return 1;
        });
        return change;
    }

    private void handle(String action, String note) {
        service.handle(TENANT, COORDINATOR, new BasApplicationHandleReqVO(1L, action, note));
    }

    @ParameterizedTest
    @CsvSource({"测试批注甲,测试批注乙", "测试批注乙,测试批注甲"})
    void wordDownloadsOnlySelectedReviewerWithoutPdfConversion(String name, String other) throws IOException {
        var file = service.designation(TENANT, ID, "docx", "  " + name + "  ");
        assertEquals("26BAS0001-专题负责人的任命-" + name + ".docx", file.filename());
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", file.contentType());
        String text = documentText(file.content());
        assertTrue(text.contains(name));
        assertFalse(text.contains(other));
        assertTrue(text.contains("测试负责人"));
        verifyNoInteractions(converter);
    }

    @ParameterizedTest
    @CsvSource({"测试批注甲,测试批注乙", "测试批注乙,测试批注甲"})
    void pdfConvertsJustTheSelectedDocument(String name, String other) throws IOException {
        byte[] converted = "%PDF-test".getBytes(StandardCharsets.US_ASCII);
        when(converter.toPdf(any(byte[].class), eq("docx"))).thenReturn(converted);
        var file = service.designation(TENANT, ID, "pdf", name);
        assertEquals("26BAS0001-专题负责人的任命-" + name + ".pdf", file.filename());
        assertEquals("application/pdf", file.contentType());
        assertArrayEquals(converted, file.content());
        var source = ArgumentCaptor.forClass(byte[].class);
        verify(converter).toPdf(source.capture(), eq("docx"));
        String text = documentText(source.getValue());
        assertTrue(text.contains(name));
        assertFalse(text.contains(other));
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "doc", ""})
    void invalidFormatIsRejected(String format) {
        assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, format, "批注人"));
        verifyNoInteractions(converter);
        verify(applications, never()).lockApplication(anyLong(), anyString());
    }

    @Test
    void reviewerTextDoesNotRequireAnAccountOrChangeTheProject() throws IOException {
        var original = row.getDetails();
        var file = service.designation(TENANT, ID, "docx", "A/B & 测试");
        assertTrue(file.filename().endsWith("A_B & 测试.docx"));
        assertTrue(documentText(file.content()).contains("A/B&amp;测试"));
        assertEquals(original, row.getDetails());
        verify(users, never()).requireActive(anyLong(), anyLong());
        verify(applications, never()).updateApplication(any(), anyInt());
    }

    @Test
    void rejectBlankMultilineOrOversizedReviewer() {
        for (String name : new String[]{null, "", "  ", "甲\n乙", "甲".repeat(101)}) {
            assertThrows(ServiceException.class, () -> service.designation(TENANT, ID, "pdf", name));
        }
        verifyNoInteractions(converter);
    }

    private void assertDesignation(String expected) throws IOException {
        var file = service.designation(TENANT, ID, "docx", "测试批注甲");
        String text = documentText(file.content());
        assertTrue(text.contains("申办者项目号:" + expected + "DesignatedStudyDirector"));
        assertFalse(text.contains("{{"));
        // 相同登记信息在上海 V2 仍按 SA/MV 规则打印。
        var shanghai = new BasApplicationDO();
        shanghai.setTenantId(123L);
        shanghai.setId(row.getId());
        shanghai.setBasNo(row.getBasNo());
        shanghai.setDetails(row.getDetails());
        shanghai.setDesignationDetails(row.getDesignationDetails());
        when(applications.selectApplication(123L, ID.toString())).thenReturn(shanghai);
        var v2 = service.designation(123L, ID, "docx", "测试批注甲");
        assertTrue(documentText(v2.content()).contains("委托方项目号:" + expected));
    }

    private static String documentText(byte[] document) throws IOException {
        try (var docx = new ZipInputStream(new ByteArrayInputStream(document))) {
            var entry = docx.getNextEntry();
            while (entry != null && !"word/document.xml".equals(entry.getName())) {
                entry = docx.getNextEntry();
            }
            assertNotNull(entry);
            return new String(docx.readAllBytes(), StandardCharsets.UTF_8).replaceAll("<[^>]+>|\\s+", "");
        }
    }

    private static BasApplicationDetailsVO details(String type, String sponsorNo, boolean blind) {
        return new BasApplicationDetailsVO("C01", "宁波免疫平台", "FDA", "M01", sponsorNo, type, "申办方",
                "分析物", "测试项目", "测试负责人", true, "S01", "血清", blind, false, null, 30L);
    }
}
