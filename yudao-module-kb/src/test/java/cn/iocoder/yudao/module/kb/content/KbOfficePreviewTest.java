package cn.iocoder.yudao.module.kb.content;

import cn.hutool.jwt.JWTUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.controller.admin.operation.KbShareController;
import cn.iocoder.yudao.module.kb.operation.KbShareService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KbOfficePreviewTest {

    private static final String SECRET = "synthetic-onlyoffice-test-secret";
    private final ObjectMapper json = new ObjectMapper();
    private final KbOfficePreview office = new KbOfficePreview(null, null, json,
            "https://office.example.test", "http://backend/admin-api/callback", SECRET);

    @Test
    void configuresPdfAsReadOnlyAndRequiresADocumentServerSignatureForItsSource() {
        var pdf = new KbDocumentStore.Attachment(UUID.randomUUID(), 1, 1, null, "preview.pdf",
                "application/pdf", 1, 9L, Instant.now());
        var config = json.valueToTree(office.shareConfiguration(3, 2, null, pdf).get("config"));
        assertEquals("pdf", config.path("documentType").asText());
        assertEquals("view", config.at("/editorConfig/mode").asText());
        assertEquals(true, config.at("/editorConfig/customization/compactToolbar").booleanValue());
        assertEquals(false, config.at("/document/permissions/download").booleanValue());
        assertEquals(false, config.at("/document/permissions/print").booleanValue());
        String url = config.at("/document/url").asText();
        String ticket = url.split("ticket=", 2)[1];

        assertThrows(ServiceException.class, () -> office.shareTicket(ticket, null));
        assertThrows(ServiceException.class, () -> office.shareTicket(ticket, "Bearer " + config.path("token").asText()));
        assertThrows(ServiceException.class, () -> office.shareTicket(ticket, signed(url + "different")));
        assertEquals(3, office.shareTicket(ticket, signed(url)).resource());
    }

    @Test
    void passesPdfBytesUnchangedToOnlyOfficeAndRejectsNativeInlinePreview(@TempDir Path directory) throws Exception {
        var files = new KbPrivateFiles(directory.toString());
        var id = UUID.randomUUID();
        byte[] original = "%PDF-1.7\nOriginal search text\n%%EOF".getBytes(StandardCharsets.UTF_8);
        Files.write(files.path(id), original);
        var pdf = new KbDocumentStore.Attachment(id, 1, 1, null, "preview.pdf",
                MediaType.APPLICATION_PDF_VALUE, original.length, 9L, Instant.now());
        var shares = mock(KbShareService.class);
        when(shares.preview("share", null, null)).thenReturn(new KbShareService.ReadAccess(3, 9, 2, null, pdf));
        when(shares.fromTicket(3, 2, null)).thenReturn(pdf);
        var controller = new KbShareController(shares, null, files, office);
        var config = json.valueToTree(office.shareConfiguration(3, 2, null, pdf).get("config"));
        String url = config.at("/document/url").asText();
        String ticket = url.split("ticket=", 2)[1];

        assertThrows(ServiceException.class, () -> controller.file("share", null));
        assertThrows(ServiceException.class, () -> controller.officeSource(ticket, null));
        var response = controller.officeSource(ticket, signed(url));
        assertEquals(MediaType.APPLICATION_PDF, response.getHeaders().getContentType());
        assertArrayEquals(original, response.getBody().getContentAsByteArray());
    }

    private static String signed(String url) {
        return "Bearer " + JWTUtil.createToken(Map.of("payload", Map.of("url", url)),
                SECRET.getBytes(StandardCharsets.UTF_8));
    }
}
