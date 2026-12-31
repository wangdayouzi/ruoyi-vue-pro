package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.MethodApplicationHistoryRespVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.MethodApplicationPageReqVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.MethodApplicationSaveReqVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.MethodApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.*;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MethodApplicationServiceTest {
    private final MethodApplicationMapper applications = mock(MethodApplicationMapper.class);
    private final MethodApplicationHistoryMapper history = mock(MethodApplicationHistoryMapper.class);
    private final ProjectMethodUsers users = mock(ProjectMethodUsers.class);
    private final MethodCounterMapper counters = mock(MethodCounterMapper.class);
    private final MethodApplicationService service = new MethodApplicationService(applications, counters,
            history, mock(ProjectMethodRequestMapper.class), users);
    private final MethodApplicationDO row = new MethodApplicationDO();

    @BeforeEach
    void setUp() {
        row.setId(1L);
        row.setTenantId(124L);
        row.setApplicantId(10L);
        row.setDirectorName("历史负责人");
        row.setMethodNo("26BILM001");
        row.setDraftNo("Draft26BILM001");
        row.setSponsor("");
        row.setAnalyte("");
        row.setMethodTitle("原方法");
        row.setRemark("");
        row.setCreatedAt(OffsetDateTime.now());
        row.setRevision(0);
        when(applications.selectApplication(124, 1)).thenReturn(row);
        when(applications.updateApplication(row, 0)).thenReturn(1);
    }

    @Test
    void tenantWidePageAndHistoryDoNotDependOnCoordinatorPermission() {
        var filter = new MethodApplicationPageReqVO();
        when(applications.countApplications(124, filter)).thenReturn(1L);
        when(applications.selectApplications(124, filter, 0L, 20)).thenReturn(List.of(row));

        var page = service.page(124, filter);
        assertEquals(1L, page.getTotal());
        assertEquals(10L, page.getList().get(0).applicantId());
        assertNull(filter.getApplicantId());
        service.history(124, 1);
        verify(history).selectHistory(124, 1);
        verify(users, never()).canCoordinate(anyLong());
    }

    @Test
    void explicitApplicantFilterIsPreservedForPageAndUnpagedExport() {
        var filter = new MethodApplicationPageReqVO();
        filter.setApplicantId(10L);
        service.page(124, filter);
        service.export(124, filter);
        verify(applications).countApplications(124, filter);
        verify(applications).selectApplications(124, filter, 0L, 20);
        verify(applications).selectApplications(124, filter, null, null);
        assertEquals(10L, filter.getApplicantId());
    }

    @Test
    void historicalRowsWithoutApplicantOrTimeCanBeListedAndExported() {
        row.setApplicantId(null);
        row.setCreatedAt(null);
        var filter = new MethodApplicationPageReqVO();
        when(applications.countApplications(124, filter)).thenReturn(1L);
        when(applications.selectApplications(124, filter, 0L, 20)).thenReturn(List.of(row));
        when(applications.selectApplications(124, filter, null, null)).thenReturn(List.of(row));
        var result = service.page(124, filter).getList().get(0);
        assertEquals(result, service.export(124, filter).get(0));
        assertNull(result.applicantId());
        assertNull(result.applicantName());
        assertNull(result.createdAt());
        verifyNoInteractions(users);
    }

    @Test
    void recordFromAnotherTenantCannotBeReadOrModified() {
        assertThrows(ServiceException.class, () -> service.history(123, 1));
        assertThrows(ServiceException.class, () -> service.update(123, 19, 1, 0, details(null)));
        verify(applications, times(2)).selectApplication(123, 1);
        verify(applications, never()).updateApplication(any(), anyInt());
        verifyNoInteractions(history);
    }

    @Test
    void updateRecordsActualOperatorWithoutChangingApplicant() {
        service.update(124, 19, 1, 0, details(null));
        assertEquals(10L, row.getApplicantId());
        verify(history).insert(eq(124L), eq(1L), eq(19L), anyString(), anyString());
    }

    @Test
    void invalidDateRangeBlocksBothListAndExport() {
        var filter = new MethodApplicationPageReqVO();
        filter.setCreatedFrom(LocalDate.of(2026, 1, 1));
        filter.setCreatedTo(LocalDate.of(2025, 12, 31));
        assertThrows(ServiceException.class, () -> service.page(124, filter));
        assertThrows(ServiceException.class, () -> service.export(124, filter));
        verifyNoInteractions(applications);
    }

    @Test
    void historicalNameSurvivesEditingAndExport() {
        service.update(124, 10, 1, 0, details(null));
        assertEquals("修改后", row.getMethodTitle());
        verify(users, never()).requireActive(anyLong(), anyLong());
        var filter = new MethodApplicationPageReqVO();
        when(applications.selectApplications(124, filter, null, null)).thenReturn(List.of(row));
        var result = service.export(124, filter).get(0);
        assertNull(result.directorId());
        assertEquals("历史负责人", result.directorName());
        assertEquals("生化平台", result.platform());
    }

    @Test
    void replacementRetainsUnboundNameInHistory() {
        var user = new AdminUserRespDTO();
        user.setNickname("新负责人");
        when(users.requireActive(124, 31L)).thenReturn(user);
        service.update(124, 10, 1, 0, details(31L));
        assertEquals(31L, row.getDirectorId());
        assertEquals("新负责人", row.getDirectorName());
        var before = ArgumentCaptor.forClass(String.class);
        verify(history).insert(eq(124L), eq(1L), eq(10L), before.capture(), anyString());
        var old = JsonUtils.parseObject(before.getValue(), MethodApplicationHistoryRespVO.Details.class);
        assertNull(old.directorId());
        assertEquals("历史负责人", old.directorName());
    }

    @Test
    void historicalPlatformStaysEmptyEvenWithBasmNumber() {
        row.setSubmittedDetails("{\"platform\":null}");
        row.setMethodNo("19BASM001");
        row.setDraftNo("Draft19BASM001V1");
        row.setApplicantId(null);
        row.setDirectorName("");
        row.setRemark("期初原备注");
        var filter = new MethodApplicationPageReqVO();
        when(applications.selectApplications(124, filter, null, null)).thenReturn(List.of(row));
        var result = service.export(124, filter).get(0);
        assertNull(result.platform());
        assertEquals("Draft19BASM001V1", result.draftNo());
        assertEquals("期初原备注", result.remark());
        assertThrows(ServiceException.class, () -> service.update(124, 19, 1, 0, details(null)));
        service.update(124, 19, 1, 0, new MethodApplicationSaveReqVO(null, "", "", "补充资料", null, null));
        assertEquals("期初原备注", row.getRemark());
        assertNull(service.export(124, filter).get(0).platform());
        verifyNoInteractions(counters);
    }

    @Test
    void editingOtherFieldsDoesNotTrimImportedRemark() {
        String original = " 备注原文 \n";
        row.setRemark(original);
        service.update(124, 19, 1, 0, new MethodApplicationSaveReqVO(null, "", "", "另一个名称", null, original));
        assertEquals(original, row.getRemark());
    }

    @Test
    void remarkOnlyChangeIsTrackedAndCanBeCleared() {
        row.setRemark("历史说明");
        service.update(124, 19, 1, 0, new MethodApplicationSaveReqVO(null, "", "", "原方法", null, ""));
        assertEquals("", row.getRemark());
        var before = ArgumentCaptor.forClass(String.class);
        var after = ArgumentCaptor.forClass(String.class);
        verify(history).insert(eq(124L), eq(1L), eq(19L), before.capture(), after.capture());
        assertEquals("历史说明", JsonUtils.parseObject(before.getValue(), MethodApplicationHistoryRespVO.Details.class).remark());
        assertEquals("", JsonUtils.parseObject(after.getValue(), MethodApplicationHistoryRespVO.Details.class).remark());
    }

    @Test
    void missingIdCannotCreateOrUnbind() {
        assertThrows(ServiceException.class, () -> service.create(124, 10, UUID.randomUUID(), details(null)));
        row.setDirectorId(31L);
        assertThrows(ServiceException.class, () -> service.update(124, 10, 1, 0, details(null)));
        verifyNoInteractions(counters, history);
    }

    private static MethodApplicationSaveReqVO details(Long id) {
        return new MethodApplicationSaveReqVO("生化平台", "申办方", "分析物", "修改后", id, null);
    }
}
