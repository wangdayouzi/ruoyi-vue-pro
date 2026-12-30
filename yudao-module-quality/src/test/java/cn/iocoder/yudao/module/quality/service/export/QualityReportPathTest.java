package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.dal.postgresql.QualityFileMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityReportPathTest {
    private static QualityReportPath path(String project) {
        return QualityReportPath.of(project + "-QC-P012", 3, "2026-12-30", "免疫");
    }

    @Test
    void onlyTheFinalNumberIsParsedAndLegacyNumbersStillDownload() {
        String project = "NB-QC-P002";
        var current = path(project);
        assertEquals("NB-QC-P002-QC-P012-V3", current.filename());
        assertEquals(current, QualityReportPath.of(project + " /QC/P012", 3, "2026-12-30", "免疫"));
        assertEquals(path("NB/QC/P002"), QualityReportPath.of("NB/QC/P002/QC/P012", 3, "2026-12-30", "免疫"));
        for (String invalid : List.of("NB-QC-P000", "NB-QC-P001x", "NB-QC-P1000", "-QC-P012")) {
            assertThrows(RuntimeException.class, () -> QualityReportPath.of(invalid, 3, "2026-12-30", "免疫"));
        }
    }

    @Test
    void literalSanitizedNamesCannotTakeOverAnotherProjectsPath() {
        var replaced = path("A/B");
        var literal = path(replaced.directory().get(2));
        assertNotEquals(replaced.directory(), literal.directory());
        assertNotEquals(path("A:B"), replaced);
        assertNotEquals(path("A_B"), replaced);
        assertNotEquals(path("É"), path("E\u0301"));
    }

    @Test
    void caseSensitiveProjectsHaveSeparateCacheKeysEvenOnWindows(@TempDir Path root) throws Exception {
        var index = mock(QualityFileMapper.class);
        var storage = new QualityFileStorage(index, root.toString());
        var projects = List.of("NB001", "nb001", "Nb001");
        var keys = projects.stream().map(project -> new QualityFileStorage.Key(124, projects.indexOf(project) + 1,
                project + "-QC-P012", path(project), "docx", null)).toList();
        assertEquals(3, keys.stream().map(key -> key.relative().toUpperCase(Locale.ROOT)).distinct().count());
        assertEquals("124/2026年/免疫/NB001/NB001-QC-P012-V3.docx", keys.get(0).relative());
        for (var key : keys) {
            String expected = key.reportNo() + "-V3";
            assertEquals(expected, key.path().filename());
            assertEquals(expected, key.path().directory().get(2) + "-QC-P012-V3");
            when(index.lockReportNumber(124, key.version(), key.reportNo())).thenReturn(1L);
            storage.save(key, expected.getBytes(StandardCharsets.UTF_8), LocalDateTime.now());
        }
        for (var key : keys) {
            assertEquals(key.reportNo() + "-V3", Files.readString(root.resolve(key.relative())));
        }
        // 不尝试带有大小写冲突风险的未加后缀旧缓存。
        var lower = keys.get(1);
        assertNull(storage.read(lower));
        verify(index).selectIndex(124, lower.version(), "docx", lower.relative(), null);
        verify(index, never()).selectIndex(124, lower.version(), "docx",
                "124/2026年/免疫/nb001/nb001-QC-P012-V3.docx", null);
    }

    @Test
    void unusualProjectNumbersRemainPortableAndDoNotLoseTheirSerialOrVersion() {
        for (String project : List.of("LPT¹.txt", "com²", "AUX .txt", "conout$", "CONIN$", "A\u202EB",
                "..\\A", "项目".repeat(46))) {
            var path = path(project);
            String segment = path.directory().get(2);
            assertNotEquals(project, segment);
            assertFalse(segment.contains("/") || segment.contains("\\"));
            assertFalse(segment.codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT
                    || Character.getType(c) == Character.LINE_SEPARATOR
                    || Character.getType(c) == Character.PARAGRAPH_SEPARATOR));
            assertTrue(path.filename().endsWith("-QC-P012-V3"));
            assertTrue((path.filename() + "-已作废.docx").getBytes(StandardCharsets.UTF_8).length <= 255);
        }
    }
}
