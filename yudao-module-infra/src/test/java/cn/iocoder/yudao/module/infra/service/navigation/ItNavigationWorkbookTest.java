package cn.iocoder.yudao.module.infra.service.navigation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.excel.core.util.ExcelUtils;
import cn.iocoder.yudao.module.infra.service.navigation.ItNavigationService.*;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItNavigationWorkbookTest {

    @Test
    void exportedWorkbookPreservesCategoryPathAndEntrySettings() throws Exception {
        ItNavigationService source = mock(ItNavigationService.class);
        Entry entry = new Entry(8L, "测试", "https://example.com/test", "测试", "入口备注", 20,
                true, true, true, 10);
        when(source.catalog(true)).thenReturn(new Catalog(
                List.of(new Category(1, null, "熙宁", 10), new Category(2, 1L, "IT/开发", 20)),
                List.of(new SystemItem(3, 0, 2, "CMS", "", "系统备注", "ep:monitor", "", false,
                        "#409EFF", 30, true, List.of(entry)))));
        try (var validator = Validation.buildDefaultValidatorFactory()) {
            ItNavigationWorkbook export = new ItNavigationWorkbook(source, mock(JdbcTemplate.class),
                    validator.getValidator());
            MockHttpServletResponse response = new MockHttpServletResponse();
            ExcelUtils.write(response, "IT 入口.xlsx", "系统入口", ItNavigationRow.class, export.exportRows());
            List<ItNavigationRow> rows = ExcelUtils.read(new MockMultipartFile("file", "it.xlsx", null,
                    response.getContentAsByteArray()), ItNavigationRow.class, 1001);
            assertEquals("熙宁 / IT\\/开发", rows.get(0).getCategory());

            ItNavigationService target = mock(ItNavigationService.class);
            when(target.catalog(true)).thenReturn(new Catalog(List.of(), List.of()));
            when(target.saveCategory(new CategorySave(null, null, "熙宁", 0))).thenReturn(10L);
            when(target.saveCategory(new CategorySave(null, 10L, "IT/开发", 0))).thenReturn(11L);
            ItNavigationWorkbook importer = new ItNavigationWorkbook(target, mock(JdbcTemplate.class),
                    validator.getValidator());
            assertEquals(new ItNavigationWorkbook.ImportResult(1, 1, 0), importer.importRows(rows));
            ArgumentCaptor<SystemSave> saved = ArgumentCaptor.forClass(SystemSave.class);
            verify(target).saveSystem(isNull(), saved.capture());
            assertEquals(11L, saved.getValue().categoryId());
            assertEquals("系统备注", saved.getValue().remark());
            assertEquals("入口备注", saved.getValue().entries().get(0).remark());
            assertTrue(saved.getValue().entries().get(0).showOnHome());
            assertEquals(10, saved.getValue().entries().get(0).homeSort());
        }
    }

    @Test
    void importSkipsExistingSystemsAndRejectsInvalidFlags() {
        ItNavigationService service = mock(ItNavigationService.class);
        when(service.catalog(true)).thenReturn(new Catalog(List.of(new Category(1, null, "熙宁", 0)),
                List.of(new SystemItem(2, 0, 1, "CMS", "", "", "", "", false, "", 0, true, List.of()))));
        ItNavigationRow row = new ItNavigationRow();
        row.setCategory("熙宁");
        row.setSystem("cms");
        row.setEntry("测试");
        row.setUrl("https://example.com");
        try (var validator = Validation.buildDefaultValidatorFactory()) {
            ItNavigationWorkbook workbook = new ItNavigationWorkbook(service, mock(JdbcTemplate.class),
                    validator.getValidator());
            assertEquals(new ItNavigationWorkbook.ImportResult(0, 0, 1), workbook.importRows(List.of(row)));
            row.setShowOnHome("未知");
            assertThrows(ServiceException.class, () -> workbook.importRows(List.of(row)));
            verify(service, never()).saveSystem(any(), any());
        }
    }
}
