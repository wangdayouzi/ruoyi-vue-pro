package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.bas.BasApplicationDetailsVO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasApplicationDO;
import cn.iocoder.yudao.module.reagent.dal.dataobject.BasDesignationTemplateDO;
import cn.iocoder.yudao.module.reagent.dal.mysql.BasDesignationTemplateMapper;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BasDesignationTemplateServiceTest {
    private final BasDesignationTemplateMapper mapper = mock(BasDesignationTemplateMapper.class);
    private final ProjectMethodUsers users = mock(ProjectMethodUsers.class);
    private final BasDesignationTemplateService service = new BasDesignationTemplateService(mapper, users);

    @Test
    void uploadedTemplateIsScopedAndAllFieldsAreResolvedOnce() throws IOException {
        var info = service.info(124);
        assertFalse(info.custom());
        assertTrue(info.required().contains("sponsorStudyNo"));
        assertEquals("申办方项目号", info.labels().get("sponsorStudyNo"));
        var tags = new ArrayList<>(info.required());
        tags.addAll(info.optional());
        var source = service.current(124).getContent();
        assertTrue(tags.stream().allMatch(key -> key.matches("[a-z][a-zA-Z0-9]*")));
        String original = text(source, "word/document.xml");
        info.required().forEach(key -> assertTrue(original.contains("{{" + key + "}}")));
        String markers = "{{" + String.join("}}|{{", tags) + "}}";
        String table = "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>" + markers
                + "</w:t></w:r></w:p></w:tc></w:tr></w:tbl>";
        var upload = edit(source, "word/document.xml", xml -> xml.replace("<w:body>", "<w:body>" + table)
                .replace("{{sponsorStudyNo}}", "{{委托方项目号}}")
                .replace("{{sponsor}}", "{{spon</w:t></w:r><w:r><w:t>sor}}"));
        upload = edit(upload, "word/header1.xml", xml -> xml.replaceFirst("</w:t>", " {{basNo}}</w:t>"));
        upload = edit(upload, "word/footer1.xml", xml -> xml.replaceFirst("</w:t>", " {{applicantName}}</w:t>"));
        service.upload(124, 9, "本地模板.docx", upload);
        var captured = ArgumentCaptor.forClass(BasDesignationTemplateDO.class);
        verify(mapper).saveTemplate(captured.capture());
        var saved = captured.getValue();
        assertEquals(124L, saved.getTenantId());
        assertEquals(9L, saved.getUpdatedBy());
        String normalized = text(saved.getContent(), "word/document.xml");
        assertTrue(normalized.contains("{{sponsorStudyNo}}"));
        assertFalse(normalized.contains("{{委托方项目号}}"));
        saved.setUpdatedAt(OffsetDateTime.now());
        when(mapper.selectTemplate(124)).thenReturn(saved);
        assertTrue(service.info(124).custom());
        assertFalse(service.info(123).custom());
        assertTrue(service.info(123).required().contains("sponsorStudyNo"));
        assertTrue(text(service.current(123).getContent(), "word/document.xml").contains("委托方项目号"));
        var user = new AdminUserRespDTO();
        user.setNickname("申请甲");
        when(users.names(124, List.of(5L))).thenReturn(Map.of(5L, user));
        var row = new BasApplicationDO();
        row.setTenantId(124L);
        row.setBasNo("27BAS0001");
        row.setApplicantId(5L);
        row.setDocumentNo(12L);
        row.setDesignationVersion(3);
        row.setCreatedAt(OffsetDateTime.parse("2027-01-01T13:00:00+08:00"));
        var details = new BasApplicationDetailsVO("C01", "宁波免疫平台", "FDA,NMPA", "M01", "SP-321", "SA",
                "测试 & 公司", "分析物甲", "项目甲", "负责人甲", true, "S01", "血清", false, true, "{{批注人}}", 1L);
        var generated = service.render(124, row, details, "SP-321", "管理甲");
        String body = text(generated, "word/document.xml");
        assertTrue(body.contains("27BAS0001|测试 &amp; 公司|SP-321|负责人甲|管理甲|12|申请甲|2027-01-01 13:00:00|项目甲|样品分析"
                + "|SA|宁波免疫平台|C01|M01|FDA、NMPA|分析物甲|是|S01|血清|否|是|{{批注人}}|3"), body);
        assertTrue(body.contains("申办者项目号: SP-321"));
        assertTrue(text(generated, "word/header1.xml").contains("27BAS0001"));
        assertTrue(text(generated, "word/footer1.xml").contains("申请甲"));
        verify(users).names(124, List.of(5L));
        service.reset(124);
        verify(mapper).resetTemplate(124);
        verify(mapper, never()).resetTemplate(123);
    }

    @Test
    void builtInMarkersAndFilledValuesKeepLabelStyle() throws Exception {
        for (long tenant : List.of(123L, 124L)) {
            byte[] template = service.current(tenant).getContent();
            byte[] filled = BasDesignationTemplate.render(template, field -> "测试ABC123");
            var styles = fieldStyles(template, "{{");
            assertEquals(service.info(tenant).required().size(), styles.size());
            assertTrue(styles.stream().allMatch(style -> style.getElementsByTagNameNS("*", "b").getLength() == 1));
            var values = fieldStyles(filled, "测试ABC123");
            assertEquals(styles.size(), values.size());
            for (int i = 0; i < styles.size(); i++) {
                assertTrue(styles.get(i).isEqualNode(values.get(i)));
            }
        }
    }

    @Test
    void customTemplateUsesTheStyleChosenInWord() throws Exception {
        var custom = edit(service.current(124).getContent(), "word/document.xml", xml ->
                xml.replaceFirst("<w:rPr>[^<]*(?:<w:[^<>]+/>)*</w:rPr>(<w:t[^>]*> [{][{]basNo)",
                        "<w:rPr><w:i/><w:sz w:val=\"28\"/></w:rPr>$1"));
        service.upload(124, 9, "自定义.docx", custom);
        var captor = ArgumentCaptor.forClass(BasDesignationTemplateDO.class);
        verify(mapper).saveTemplate(captor.capture());
        var filled = BasDesignationTemplate.render(captor.getValue().getContent(), field -> "测试ABC123");
        var first = fieldStyles(filled, "测试ABC123").get(0);
        assertEquals(1, first.getElementsByTagNameNS("*", "i").getLength());
        assertEquals("28", first.getElementsByTagNameNS("*", "sz").item(0).getAttributes()
                .getNamedItem("w:val").getNodeValue());
    }

    private static List<org.w3c.dom.Element> fieldStyles(byte[] source, String marker) throws Exception {
        var styles = new ArrayList<org.w3c.dom.Element>();
        try (var in = new ZipInputStream(new ByteArrayInputStream(source))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                if (!"word/document.xml".equals(entry.getName())) {
                    continue;
                }
                var factory = javax.xml.parsers.DocumentBuilderFactory.newNSInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                var doc = factory.newDocumentBuilder().parse(in);
                var runs = doc.getElementsByTagNameNS("*", "r");
                for (int i = 0; i < runs.getLength(); i++) {
                    var run = (org.w3c.dom.Element) runs.item(i);
                    if (run.getTextContent().contains(marker)) {
                        styles.add((org.w3c.dom.Element) run.getElementsByTagNameNS("*", "rPr").item(0));
                    }
                }
                break;
            }
        }
        return styles;
    }

    @Test
    void invalidTemplateCannotReplaceExistingFile() throws IOException {
        var source = service.current(124).getContent();
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "假.docx", new byte[]{1, 2}));
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "非法.docm", source));
        assertThrows(ServiceException.class, () -> service.upload(999, 9, "非法.docx", source));
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "大.docx", new byte[5242881]));
        for (var value : List.of("固定值", "{{未知}}", "{{basNo", "{{basNo}}".repeat(501))) {
            var invalid = edit(source, "word/document.xml", xml -> xml.replace("{{basNo}}", value));
            assertThrows(ServiceException.class, () -> service.upload(124, 9, "无效.docx", invalid));
        }
        var missingNumber = edit(source, "word/document.xml", xml -> xml.replace("{{sponsorStudyNo}}", "固定编号"));
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "缺项目号.docx", missingNumber));
        var external = edit(source, "word/_rels/document.xml.rels", xml ->
                xml.replaceFirst("<Relationship ", "<Relationship TargetMode=\"External\" "));
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "外部.docx", external));
        var shanghai = service.current(123).getContent();
        assertThrows(ServiceException.class, () -> service.upload(124, 9, "缺申办方.docx", shanghai));
        verify(mapper, never()).saveTemplate(any());
    }

    private static String text(byte[] docx, String part) throws IOException {
        try (var in = new ZipInputStream(new ByteArrayInputStream(docx))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                if (part.equals(entry.getName())) {
                    return new String(in.readAllBytes(), StandardCharsets.UTF_8).replaceAll("<[^>]+>", "");
                }
            }
        }
        throw new IOException(part);
    }

    private static byte[] edit(byte[] docx, String part, UnaryOperator<String> change) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var in = new ZipInputStream(new ByteArrayInputStream(docx));
             var out = new ZipOutputStream(bytes)) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                if (part.equals(entry.getName())) {
                    String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    String changed = change.apply(xml);
                    assertNotEquals(xml, changed);
                    out.write(changed.getBytes(StandardCharsets.UTF_8));
                } else {
                    in.transferTo(out);
                }
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
