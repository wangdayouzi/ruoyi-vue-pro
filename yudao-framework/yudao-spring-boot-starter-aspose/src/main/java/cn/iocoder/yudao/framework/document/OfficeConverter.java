package cn.iocoder.yudao.framework.document;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import org.apache.pdfbox.Loader;

/** 转换引擎仅接收 Office 文件，模板语法由各业务在开发时选定。 */
public interface OfficeConverter {
    byte[] toPdf(byte[] source, String extension) throws IOException;

    default byte[] toPdf(WordForm form) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        form.writeDocx(out);
        return toPdf(out.toByteArray(), "docx");
    }

    static int pageCount(byte[] pdf) throws IOException {
        try (var document = Loader.loadPDF(pdf)) {
            return document.getNumberOfPages();
        }
    }

    static String format(String extension) {
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "doc", "docx", "xls", "xlsx", "ppt", "pptx" -> extension.toLowerCase(Locale.ROOT);
            default -> throw new IllegalArgumentException("不支持的 Office 格式");
        };
    }
}
