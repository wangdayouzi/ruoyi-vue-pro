package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbAttachmentTextTest {

    @TempDir
    Path dir;

    @Test
    void wordKeepsCaseAndTablesBeyondTheOldIndexLimit() throws Exception {
        var path = dir.resolve("policy.docx");
        var file = word(path, 270_000);
        String index = KbAttachmentText.forIndex(file, path);
        assertTrue(index.contains("表格终点AbC-123"));
        String text = KbAttachmentText.read(file, path);
        assertTrue(text.indexOf("项目编号") < text.indexOf("表格终点AbC-123"));
        assertTrue(text.contains("执行日期") && text.contains("2026-12-25"));
    }

    @Test
    void indexIsBoundedAndFullReadIsNeverSilentlyTruncated() throws Exception {
        var path = dir.resolve("long.docx");
        var file = word(path, 540_000);
        String index = KbAttachmentText.forIndex(file, path);
        assertTrue(index.length() > 250_000 && index.length() <= 500_000);
        assertFalse(index.contains("表格终点"));
        assertTrue(KbAttachmentText.read(file, path).contains("表格终点"));
        var oversize = word(path, 2_050_000);
        var error = assertThrows(ServiceException.class, () -> KbAttachmentText.read(oversize, path));
        assertTrue(error.getMessage().contains("200 万"));
    }

    @Test
    void pdfIncludesBothPagesAndReportsMissingTextOrEncryption() throws Exception {
        var path = dir.resolve("policy.pdf");
        var file = pdf(path, true, false);
        var text = KbAttachmentText.read(file, path);
        assertTrue(text.contains("Start-AbC") && text.contains("End-XyZ"));
        assertTrue(KbAttachmentText.forIndex(file, path).contains("End-XyZ"));

        var scan = pdf(path, false, false);
        var noText = assertThrows(ServiceException.class, () -> KbAttachmentText.read(scan, path));
        assertTrue(noText.getMessage().contains("OCR"));
        var protectedPdf = pdf(path, true, true);
        assertTrue(KbAttachmentText.forIndex(protectedPdf, path).isEmpty());
        var denied = assertThrows(ServiceException.class, () -> KbAttachmentText.read(protectedPdf, path));
        assertTrue(denied.getMessage().contains("加密"));
    }

    private static Attachment word(Path path, int length) throws IOException {
        try (var word = new XWPFDocument(); var output = Files.newOutputStream(path)) {
            var body = new StringBuilder(length);
            for (int i = 0; body.length() < length; i++) body.append(i).append(" ReadMe ");
            word.createParagraph().createRun().setText(body.toString());
            var table = word.createTable(2, 2);
            table.getRow(0).getCell(0).setText("项目编号");
            table.getRow(0).getCell(1).setText("执行日期");
            table.getRow(1).getCell(0).setText("表格终点AbC-123");
            table.getRow(1).getCell(1).setText("2026-12-25");
            word.write(output);
        }
        return attachment(path, "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    private static Attachment pdf(Path path, boolean withText, boolean encrypted) throws IOException {
        try (var pdf = new PDDocument()) {
            for (String value : new String[]{"Start-AbC", "End-XyZ"}) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var out = new PDPageContentStream(pdf, page)) {
                    out.addRect(20, 20, 200, 100);
                    out.stroke();
                    if (withText) {
                        out.beginText();
                        out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        out.newLineAtOffset(50, 60);
                        out.showText(value);
                        out.endText();
                    }
                }
            }
            if (encrypted) {
                pdf.protect(new StandardProtectionPolicy("owner", "reader", new AccessPermission()));
            }
            pdf.save(path.toFile());
        }
        return attachment(path, "application/pdf");
    }

    private static Attachment attachment(Path path, String type) throws IOException {
        return new Attachment(UUID.randomUUID(), 1, 2, null, path.getFileName().toString(),
                type, Files.size(path), 3L, Instant.now());
    }
}
