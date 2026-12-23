package cn.iocoder.yudao.framework.document;

import cn.iocoder.yudao.framework.aspose.core.util.ExcelTemplateUtils;
import cn.iocoder.yudao.framework.aspose.core.util.SlidesUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public final class AsposeOfficeConverter implements OfficeConverter {
    @Override
    public byte[] toPdf(WordForm form) throws Exception {
        return form.nativePdf(false);
    }

    @Override
    public byte[] toPdf(byte[] source, String extension) throws IOException {
        String format = OfficeConverter.format(extension);
        try (var input = new ByteArrayInputStream(source)) {
            return switch (format) {
                case "doc", "docx" -> WordForm.open(input).nativePdf(true);
                case "xls", "xlsx" -> ExcelTemplateUtils.excelToPdf(source, false, false);
                case "ppt", "pptx" -> {
                    var output = new ByteArrayOutputStream();
                    SlidesUtils.pptxToPdf(input, output);
                    yield output.toByteArray();
                }
                default -> throw new IllegalArgumentException(format);
            };
        } catch (Exception ex) {
            throw new IOException("Office 转 PDF 失败", ex);
        }
    }
}
