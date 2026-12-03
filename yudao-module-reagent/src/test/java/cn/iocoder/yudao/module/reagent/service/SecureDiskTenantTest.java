package cn.iocoder.yudao.module.reagent.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.reagent.dal.pg.SecureDiskFormRepository;
import cn.iocoder.yudao.module.reagent.service.securedisk.SecureDiskFormService;
import cn.iocoder.yudao.module.reagent.service.securedisk.SecureDiskPdfRenderer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SecureDiskTenantTest {

    private final SecureDiskFormRepository repository = mock(SecureDiskFormRepository.class);
    private final SecureDiskFormService service = new SecureDiskFormService(repository, mock(SecureDiskPdfRenderer.class));

    @AfterEach
    void clearTenant() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void enabledModeRejectsMissingOrUnboundTenant() {
        ReflectionTestUtils.setField(service, "tenantEnabled", true);
        assertThrows(ServiceException.class, service::rules);
        verifyNoInteractions(repository);

        TenantContextHolder.setTenantId(302L);
        assertThrows(ServiceException.class, service::rules);
        verify(repository, never()).findEnabledRules(anyLong());
    }

    @Test
    void ningboUsesItsCounterAndDoesNotReportShanghaiTemplateAsReady() {
        ReflectionTestUtils.setField(service, "tenantEnabled", true);
        TenantContextHolder.setTenantId(302L);
        when(repository.findSite(302L)).thenReturn(List.of(Map.of("site", "NINGBO", "number_prefix", "NB-TEST")));
        when(repository.currentTime()).thenReturn(OffsetDateTime.parse("2026-12-01T00:00:00+08:00"));
        when(repository.findCounter(302L, 2026)).thenReturn(List.of(Map.of("next_no", 37, "version", 3)));

        assertFalse(service.siteInfo().templateReady());
        var preview = service.confirmationPreview();
        assertEquals("NB-TEST", preview.numberPrefix());
        assertEquals(37, preview.nextSequence());
        assertEquals(3, preview.version());
        verify(repository, never()).findCounter(eq(1L), anyInt());
    }

    @Test
    void disabledModeUsesExistingShanghaiScope() {
        TenantContextHolder.setTenantId(302L);
        assertEquals("SHANGHAI", service.siteInfo().site());
        assertTrue(service.siteInfo().templateReady());
        service.rules();
        verify(repository).findEnabledRules(1L);
        verify(repository, never()).findSite(anyLong());
    }

    @Test
    void pdfActionsUseTheSelectedTenantAndApplicationScope() throws Exception {
        ReflectionTestUtils.setField(service, "tenantEnabled", true);
        TenantContextHolder.setTenantId(302L);
        when(repository.findSite(302L)).thenReturn(List.of(Map.of("site", "NINGBO", "number_prefix", "NB")));
        var login = new LoginUser();
        login.setId(55L);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, List.of()));

        byte[] pdf = {1, 2, 3};
        when(repository.findPdf(302L, null, 42L)).thenReturn(List.of(Map.of("pdf", pdf)));
        when(repository.lockPdfSource(302L, null, 42L)).thenReturn(List.of(Map.of("has_pdf", true)));

        assertThrows(ServiceException.class, () -> service.pdf(42L, false));
        assertThrows(ServiceException.class, () -> service.generatePdf(42L, false));
        assertArrayEquals(pdf, service.pdf(42L, true).content());
        assertTrue(service.generatePdf(42L, true));
        verify(repository).findPdf(302L, 55L, 42L);
        verify(repository).lockPdfSource(302L, 55L, 42L);
    }
}
