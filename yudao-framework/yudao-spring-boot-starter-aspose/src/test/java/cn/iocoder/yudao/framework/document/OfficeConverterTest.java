package cn.iocoder.yudao.framework.document;

import cn.iocoder.yudao.framework.aspose.config.YudaoAsposeAutoConfiguration;
import com.aspose.cells.SaveFormat;
import com.aspose.cells.Workbook;
import com.aspose.slides.Presentation;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;

import static com.aspose.slides.SaveFormat.Pptx;
import static org.junit.jupiter.api.Assertions.assertEquals;

class OfficeConverterTest {
    @Test
    void asposeSpreadsheetAndSlides() throws Exception {
        new YudaoAsposeAutoConfiguration().initLicense();
        var converter = new AsposeOfficeConverter();
        var bytes = new ByteArrayOutputStream();
        var workbook = new Workbook();
        try {
            workbook.getWorksheets().get(0).getCells().get("A1").putValue("test");
            workbook.save(bytes, SaveFormat.XLSX);
            assertEquals(1, OfficeConverter.pageCount(converter.toPdf(bytes.toByteArray(), "xlsx")));
        } finally {
            workbook.dispose();
        }
        bytes.reset();
        var slides = new Presentation();
        try {
            slides.save(bytes, Pptx);
            assertEquals(1, OfficeConverter.pageCount(converter.toPdf(bytes.toByteArray(), "pptx")));
        } finally {
            slides.dispose();
        }
    }

}
