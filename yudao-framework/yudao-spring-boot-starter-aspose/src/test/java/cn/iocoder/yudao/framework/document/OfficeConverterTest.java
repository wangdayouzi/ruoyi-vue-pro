package cn.iocoder.yudao.framework.document;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class OfficeConverterTest {
    @Test
    void asposeSpreadsheetAndSlides() throws Exception {
        new cn.iocoder.yudao.framework.aspose.config.YudaoAsposeAutoConfiguration().initLicense();
        var converter = new AsposeOfficeConverter();
        var bytes = new java.io.ByteArrayOutputStream();
        var workbook = new com.aspose.cells.Workbook();
        try {
            workbook.getWorksheets().get(0).getCells().get("A1").putValue("test");
            workbook.save(bytes, com.aspose.cells.SaveFormat.XLSX);
            assertEquals(1, OfficeConverter.pageCount(converter.toPdf(bytes.toByteArray(), "xlsx")));
        } finally {
            workbook.dispose();
        }
        bytes.reset();
        var slides = new com.aspose.slides.Presentation();
        try {
            slides.save(bytes, com.aspose.slides.SaveFormat.Pptx);
            assertEquals(1, OfficeConverter.pageCount(converter.toPdf(bytes.toByteArray(), "pptx")));
        } finally {
            slides.dispose();
        }
    }

}
