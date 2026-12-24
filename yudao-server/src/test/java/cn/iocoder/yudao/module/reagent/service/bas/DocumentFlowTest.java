package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.aspose.config.YudaoAsposeAutoConfiguration;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.document.*;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.ReagentReceiptReqVO;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.SecureDiskFormModels.InstrumentOption;
import cn.iocoder.yudao.module.reagent.service.ReagentReceiptServiceImpl;
import cn.iocoder.yudao.module.reagent.service.securedisk.SecureDiskPdfRenderer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class DocumentFlowTest {
    private final OfficeConverter converter = new AsposeOfficeConverter();

    @BeforeAll
    static void init() {
        new YudaoAsposeAutoConfiguration().initLicense();
    }

    @Test
    void designation() throws Exception {
        byte[] word = BasDesignationTemplate.render("BAS123", "NA", "测试负责人", "测试经理");
        assertTrue(OfficeConverter.pageCount(converter.toPdf(word, "docx")) > 0);
    }

    @Test
    void receipt() throws Exception {
        var request = new ReagentReceiptReqVO();
        request.setBasId("BAS123");
        request.setName("试剂测试");
        var response = new MockHttpServletResponse();
        new ReagentReceiptServiceImpl().generateReceipt(request, response);
        var form = WordForm.open(new ByteArrayInputStream(response.getContentAsByteArray()));
        assertEquals(1, form.replace("试剂测试", "验证"));
        assertTrue(response.getHeader("Content-Disposition").contains("BAS123"));
    }

    @Test
    void shanghai() throws Exception {
        byte[] template = new ClassPathResource("templates/secure-disk-shanghai.docx").getContentAsByteArray();
        byte[] pdf = new SecureDiskPdfRenderer(converter).render(template, "BAS123", "user", "EMR",
                "test", List.of("R1"), List.of(new InstrumentOption("EMR", "EMR", 1)));
        assertEquals(1, OfficeConverter.pageCount(pdf));
    }

    @Test
    void oversizedFormRetriesOnceAndRejectsSecondOverflow() throws Exception {
        var calls = new AtomicInteger();
        byte[] template = new ClassPathResource("templates/secure-disk-shanghai.docx").getContentAsByteArray();
        var options = IntStream.range(0, 30)
                .mapToObj(i -> new InstrumentOption("I" + i, "I" + i, i)).toList();
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.save(out);
        }
        OfficeConverter overflow = (source, format) -> {
            calls.incrementAndGet();
            assertEquals("docx", format);
            return out.toByteArray();
        };
        var ex = assertThrows(ServiceException.class,
                () -> new SecureDiskPdfRenderer(overflow).render(template, "BAS123", "user", "I1",
                        "test", List.of("R1"), options));
        assertTrue(ex.getMessage().contains("超出一页"));
        assertEquals(2, calls.get());
    }
}
