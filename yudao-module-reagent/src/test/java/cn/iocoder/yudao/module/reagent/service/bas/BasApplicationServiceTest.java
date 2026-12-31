package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationDetailsVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationHandleReqVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationChangeDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationChangeMapper;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasApplicationMapper;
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
import java.util.UUID;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BasApplicationServiceTest {
    private static final UUID ID = UUID.randomUUID();
    private static final long TENANT = 124, APPLICANT = 10, COORDINATOR = 20;
    private final BasApplicationMapper applications = mock(BasApplicationMapper.class);
    private final BasApplicationChangeMapper changes = mock(BasApplicationChangeMapper.class);
    private final ProjectMethodUsers users = mock(ProjectMethodUsers.class);
    private final OfficeConverter converter = mock(OfficeConverter.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final BasApplicationService service = new BasApplicationService(converter, applications, changes,
            mock(BasCounterMapper.class), mock(ProjectMethodRequestMapper.class), users,
            mock(NotifyMessageSendApi.class), events);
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
        assertThrows(ServiceException.class, () -> service.designation(TENANT, APPLICANT, ID));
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
    @CsvSource({"新负责人,APPROVE", "测试负责人,APPROVE", "新负责人,REJECT"})
    void singleDirectorChangeWaitsForDecision(String name, String action) {
        var user = new AdminUserRespDTO();
        user.setNickname(name);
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

    private void assertDesignation(String expected) throws IOException {
        service.designation(TENANT, APPLICANT, ID);
        var documents = ArgumentCaptor.forClass(byte[].class);
        verify(converter, times(2)).toPdf(documents.capture(), eq("docx"));
        for (byte[] document : documents.getAllValues()) {
            try (var docx = new ZipInputStream(new ByteArrayInputStream(document))) {
                var entry = docx.getNextEntry();
                while (entry != null && !"word/document.xml".equals(entry.getName())) {
                    entry = docx.getNextEntry();
                }
                assertNotNull(entry);
                String text = new String(docx.readAllBytes(), StandardCharsets.UTF_8).replaceAll("<[^>]+>|\\s+", "");
                assertTrue(text.contains("委托方项目号:" + expected));
            }
        }
    }

    private static BasApplicationDetailsVO details(String type, String sponsorNo, boolean blind) {
        return new BasApplicationDetailsVO("C01", "宁波免疫平台", "FDA", "M01", sponsorNo, type, "申办方",
                "分析物", "测试项目", "测试负责人", true, "S01", "血清", blind, false, null, 30L);
    }
}
