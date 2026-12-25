package cn.iocoder.yudao.module.kb.content;

import cn.iocoder.yudao.module.kb.content.KbDocumentStore.Attachment;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.apache.tika.exception.AccessPermissionException;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.microsoft.OfficeParser;
import org.apache.tika.parser.microsoft.OfficeParserConfig;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.parser.pdf.AccessChecker;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;

/** 按需读取保留原文大小写。索引允许截短，直接读取不能将截断结果当作全文。 */
@Slf4j
public final class KbAttachmentText {

    private static final long MIB = 1024L * 1024;
    private static final int INDEX_LIMIT = 500_000;
    private static final int READ_LIMIT = 2_000_000;
    private static final Tika TIKA = new Tika();

    private KbAttachmentText() {}

    private static Parser parser(String contentType) {
        return switch (contentType) {
            case "application/pdf" -> new PDFParser();
            case "application/msword" -> new OfficeParser();
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> new OOXMLParser();
            default -> null;
        };
    }

    public static String forIndex(Attachment file, Path path) {
        if (KbPrivateFiles.isVideoMime(file.contentType())) return "";
        try {
            var parser = parser(file.contentType());
            if (file.sizeBytes() > (parser == null ? 20 : 50) * MIB) return "";
            if (parser != null) return extract(file, path, parser, INDEX_LIMIT);
            try (var stream = TikaInputStream.get(path)) {
                return TIKA.parseToString(stream, metadata(file), 200_000);
            }
        } catch (Exception failure) {
            log.debug("知识库附件未提取正文，错误类型={}", failure.getClass().getSimpleName());
            return "";
        }
    }

    static String read(Attachment file, Path path) {
        var parser = parser(file.contentType());
        if (parser == null) throw invalidParamException("仅支持读取 DOC、DOCX 和 PDF 正文");
        String text;
        try {
            text = extract(file, path, parser, READ_LIMIT);
        } catch (EncryptedDocumentException | AccessPermissionException denied) {
            throw invalidParamException("文件已加密或限制文字提取，请查阅原文件");
        } catch (Exception failure) {
            if (WriteLimitReachedException.isWriteLimitReached(failure)) {
                throw invalidParamException("正文超过 200 万字符，请下载原文件查阅");
            }
            log.warn("知识库附件正文读取失败，附件编号={}，错误类型={}", file.id(), failure.getClass().getSimpleName());
            throw invalidParamException("无法解析文件正文，请检查原文件是否完好");
        }
        if (text.isBlank()) throw invalidParamException("未提取到可读文字，扫描件或图片需先进行 OCR 识别");
        return text;
    }

    private static Metadata metadata(Attachment file) {
        var metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, file.filename());
        metadata.set(Metadata.CONTENT_TYPE, file.contentType());
        return metadata;
    }

    private static String extract(Attachment file, Path path, Parser parser, int limit)
            throws IOException, TikaException, SAXException {
        var context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, NO_EMBEDDED);
        if (parser instanceof PDFParser) {
            var pdf = new PDFParserConfig();
            pdf.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
            pdf.setAccessChecker(new AccessChecker(false));
            pdf.setExtractBookmarksText(false);
            pdf.setExtractAnnotationText(false);
            pdf.setCatchIntermediateIOExceptions(false);
            context.set(PDFParserConfig.class, pdf);
        } else {
            var office = new OfficeParserConfig();
            office.setIncludeDeletedContent(false);
            office.setIncludeMoveFromContent(false);
            office.setExtractMacros(false);
            context.set(OfficeParserConfig.class, office);
        }
        var body = new BodyContentHandler(limit);
        try (var input = TikaInputStream.get(path)) {
            parser.parse(input, body, metadata(file), context);
        } catch (SAXException | TikaException | IOException failure) {
            if (limit != INDEX_LIMIT || !WriteLimitReachedException.isWriteLimitReached(failure)) throw failure;
        }
        return body.toString().strip();
    }

    // 只读当前文档，不递归提取内嵌附件、脚本和图片。
    private static final EmbeddedDocumentExtractor NO_EMBEDDED = new EmbeddedDocumentExtractor() {
        @Override
        public boolean shouldParseEmbedded(Metadata metadata) {
            return false;
        }

        @Override
        public void parseEmbedded(InputStream stream, ContentHandler handler, Metadata metadata, boolean outputHtml) {
        }
    };
}
