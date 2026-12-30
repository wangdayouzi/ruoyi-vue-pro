package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.quality.controller.admin.review.QualityTemplateController;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.dal.postgresql.QualityTemplateMapper;
import cn.iocoder.yudao.module.quality.service.QualityAccess;
import cn.iocoder.yudao.module.quality.service.export.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class QualityTemplateServiceTest {

    @Test
    void exampleIsManagerOnlyAndDoesNotSwitchTheActiveTemplate() throws Exception {
        var mapper = mock(QualityTemplateMapper.class);
        var access = mock(QualityAccess.class);
        var renderer = new QualityReviewWordRenderer();
        var service = new QualityTemplateService(mapper, access, renderer);
        assertThrows(AccessDeniedException.class, service::example);
        verify(access).require("review:query");
        when(access.all("review")).thenReturn(true);
        var mvc = MockMvcBuilders.standaloneSetup(new QualityTemplateController(service)).build();
        mvc.perform(get("/quality/review/template/example"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .andExpect(content().bytes(renderer.defaultTemplate()));
        when(access.tenant()).thenReturn(123L);
        mvc.perform(get("/quality/review/template/example"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(renderer.defaultTemplate("tpl3-sh")));
        verifyNoInteractions(mapper);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "QC_TEST_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.*")
    void templateHistoryAndTenantScope() throws Exception {
        var ds = new DriverManagerDataSource(System.getenv("QC_TEST_URL"), "postgres", "");
        var session = QualityTestMappers.create(ds);
        var access = mock(QualityAccess.class);
        when(access.actor()).thenReturn(19L);
        when(access.tenant()).thenAnswer(call -> TenantContextHolder.getRequiredTenantId());
        var renderer = new QualityReviewWordRenderer();
        var mapper = session.getMapper(QualityTemplateMapper.class);
        var templates = new QualityTemplateService(mapper, access, renderer);
        var original = renderer.defaultTemplate();
        var legacy = new ClassPathResource("templates/quality/review/v6/report.docx").getContentAsByteArray();
        var upload = new MockMultipartFile("file", "自定义.docx", null, original);
        var files = new QualityReportFiles(mock(QualityFileStorage.class), renderer, mock(OfficeConverter.class), templates);
        try {
            TenantContextHolder.setTenantId(1L);
            new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx -> {
                tx.setRollbackOnly();
                assertThrows(AccessDeniedException.class, templates::get);
                assertThrows(AccessDeniedException.class, () -> templates.upload("tpl3", upload));
                when(access.all("review")).thenReturn(true);
                assertTrue(templates.get().builtin());
                assertEquals("tpl3", templates.currentVersion());
                assertThrows(ServiceException.class, () -> templates.upload("tpl3",
                        new MockMultipartFile("file", "测试.docx", null, new byte[]{1, 2})));
                assertThrows(ServiceException.class, () -> templates.upload("tpl3",
                        new MockMultipartFile("file", "测试.docm", null, original)));
                assertThrows(ServiceException.class, () -> templates.upload("tpl3",
                        new MockMultipartFile("file", "旧模板.docx", null, legacy)));
                assertEquals("tpl3", templates.get().version());
                // 旧环境中已经上传的自定义版仍可下载和补生成，升级后新上传的模板必须含占位符。
                mapper.insert(1L, "旧模板.docx", legacy, 19L);
                var oldCustom = templates.get();
                assertFalse(oldCustom.builtin());
                assertArrayEquals(legacy, assertDoesNotThrow(() -> templates.download(oldCustom.version())));
                assertArrayEquals(original, assertDoesNotThrow(templates::example));
                assertEquals(oldCustom.version(), templates.currentVersion());
                mapper.insert(1L, "QC项目审核报告模板-V6.docx", null, 19L);
                var oldReset = templates.get();
                assertTrue(oldReset.builtin());
                assertEquals("宁波-QC项目审核报告-V6-模板.docx", oldReset.filename());
                assertEquals("tpl3", templates.currentVersion());
                assertArrayEquals(original, assertDoesNotThrow(() -> templates.download(oldReset.version())));
                var first = templates.upload(oldReset.version(), upload);
                assertFalse(first.builtin());
                assertEquals("自定义.docx", first.filename());
                assertEquals(first.version(), templates.currentVersion());
                assertArrayEquals(original, assertDoesNotThrow(() -> templates.download(first.version())));
                assertThrows(ServiceException.class, () -> templates.reset(oldReset.version()));
                TenantContextHolder.setTenantId(124L);
                assertTrue(templates.get().builtin());
                assertThrows(ServiceException.class, () -> templates.download(first.version()));
                assertThrows(ServiceException.class, () -> files.get(source(124, first.version()), false));
                TenantContextHolder.setTenantId(1L);
                var reset = templates.reset(first.version());
                assertTrue(reset.builtin());
                assertNotEquals("tpl3", reset.version());
                assertEquals("tpl3", templates.currentVersion());
                assertThrows(ServiceException.class, () -> templates.upload("tpl3", upload));
                assertArrayEquals(original, assertDoesNotThrow(() -> templates.download(reset.version())));
                // 补生成保留历史模板，即便此时没有登录租户。
                TenantContextHolder.clear();
                for (var version : List.of("v6", "tpl1", "tpl1-sh", "tpl2", "tpl2-sh", "tpl3", oldCustom.version(), first.version())) {
                    assertTrue(assertDoesNotThrow(() -> files.get(source(1, version), false)).length > 0);
                }
                assertTrue(assertDoesNotThrow(() -> files.get(source(123, "tpl3-sh"), false)).length > 0);
            });
        } finally {
            files.shutdown();
            TenantContextHolder.clear();
        }
    }

    private static QualityReportFiles.Source source(long tenant, String version) {
        var form = new ReviewForm("SH001", "IMMUNE", 1L, 2L, "2026-11-02", "2026-11-02", "2026-11-09",
                null, null, null, null, null, null, false,
                List.of(new ReviewForm.Item(UUID.randomUUID(), "DTS", "分析批 1")), List.of(), null);
        var snapshot = new ReviewForm.Snapshot(form, "免疫", "SD", "QC");
        return new QualityReportFiles.Source(tenant, 10, 1, "SH001-QC-P001", version, snapshot);
    }
}
