package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.helpers.DefaultHandler;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

/** QC 模板只接受普通 DOCX 文档、内嵌位图和页码域。所有部件均在内存中限量读取。 */
record QualityTemplateDocument(Map<String, byte[]> parts, Document main, Map<String, Document> headersAndFooters) {
    private static final int MAX_PARTS = 256;
    private static final int MAX_EXPANDED = 20 * 1024 * 1024;
    private static final int MAX_XML = 2 * 1024 * 1024;
    private static final String MAIN = "word/document.xml";
    private static final Pattern HEADER_FOOTER = Pattern.compile("word/(header|footer)[0-9]*\\.xml");
    private static final String CONTENT_TYPES = "[Content_Types].xml";
    private static final String PACKAGE_RELS = "_rels/.rels";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
    private static final Pattern IMAGE = Pattern.compile("(word/media/[^/]+|docProps/thumbnail)\\.(png|jpe?g|gif|bmp)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_FIELD = Pattern.compile("(?i)(PAGE|NUMPAGES|SECTIONPAGES)(\\s+\\\\\\*\\s+(MERGEFORMAT|CHARFORMAT|ARABIC|ROMAN))*");
    private static final Set<String> BLOCKED = Set.of("altChunk", "subDoc", "object", "OLEObject", "control",
            "attachedTemplate", "mailMerge", "dataBinding", "script", "externalData", "webExtension", "include");

    static QualityTemplateDocument read(byte[] bytes, boolean verifyParts) {
        check(bytes != null && bytes.length > 0 && bytes.length <= QualityReviewWordRenderer.MAX_TEMPLATE_BYTES,
                "请上传不超过 5 MB 的 DOCX 模板");
        try {
            Map<String, byte[]> parts = unpack(bytes);
            DocumentBuilder parser = parser();
            Document main = parser.parse(new ByteArrayInputStream(parts.get(MAIN)));
            Map<String, Document> headers = new LinkedHashMap<>();
            for (var part : parts.entrySet()) {
                String name = part.getKey();
                boolean header = HEADER_FOOTER.matcher(name).matches();
                if (!verifyParts && !header) continue;
                if (IMAGE.matcher(name).matches()) {
                    validateImage(part.getValue());
                    continue;
                }
                Document xml = MAIN.equals(name) ? main : parser.parse(new ByteArrayInputStream(part.getValue()));
                if (header && xml.getDocumentElement().getTextContent().contains("{")) headers.put(name, xml);
                if (verifyParts) {
                    if (CONTENT_TYPES.equals(name)) validateContentTypes(xml);
                    else if (name.endsWith(".rels")) validateRelationships(name, xml, parts);
                    else validateXml(xml);
                }
            }
            return new QualityTemplateDocument(parts, main, headers);
        } catch (ServiceException known) {
            throw known;
        } catch (Exception invalid) {
            throw invalidParamException("模板文件损坏或格式无效，请用 Word 另存为未加密的 DOCX");
        }
    }

    private static Map<String, byte[]> unpack(byte[] bytes) throws Exception {
        Map<String, byte[]> parts = new LinkedHashMap<>();
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int remaining = MAX_EXPANDED;
        // 读取中央目录，避免只有本地文件头的截断文件通过校验。
        try (var zip = ZipFile.builder().setByteArray(bytes).get()) {
            var entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                check(seen.size() < MAX_PARTS && seen.add(name), "模板包含重复部件或部件过多");
                check((entry.getMethod() == ZipEntry.DEFLATED || entry.getMethod() == ZipEntry.STORED)
                        && zip.canReadEntryData(entry) && !entry.isUnixSymlink(), "模板包含不支持的压缩方式或链接");
                check(!name.startsWith("/") && !name.contains("\\") && !name.contains(":")
                        && !name.contains("//") && !name.contains("../") && !name.contains("./")
                        && !name.contains("%"), "模板内存在非法路径");
                boolean image = IMAGE.matcher(name).matches();
                check(entry.isDirectory() || image || name.endsWith(".xml") || name.endsWith(".rels"),
                        "模板包含宏、嵌入对象或不支持的文件，请仅使用 DOCX 和内嵌位图");
                int limit = entry.isDirectory() ? 0 : image ? remaining : Math.min(remaining, MAX_XML);
                check(entry.getSize() >= 0 && entry.getSize() <= limit, "模板解压后过大或单个 XML 部件超过 2 MB");
                byte[] data;
                try (var input = zip.getInputStream(entry)) {
                    data = input.readNBytes((int) entry.getSize() + 1);
                }
                var crc = new CRC32();
                crc.update(data);
                check(data.length == entry.getSize() && crc.getValue() == entry.getCrc(), "模板文件损坏，请重新保存后上传");
                remaining -= data.length;
                if (!entry.isDirectory()) parts.put(name, data);
            }
        }
        check(parts.keySet().containsAll(List.of(CONTENT_TYPES, PACKAGE_RELS, MAIN)),
                "模板缺少必要部件，请上传完整的 DOCX 文件");
        return parts;
    }

    private static void validateImage(byte[] data) throws Exception {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(input);
            check(readers.hasNext(), "请使用内嵌 PNG、JPEG、GIF 或 BMP 位图");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                check(Set.of("png", "jpeg", "gif", "bmp").contains(reader.getFormatName().toLowerCase(Locale.ROOT))
                        && (long) reader.getWidth(0) * reader.getHeight(0) <= 40_000_000L, "模板图片格式不支持或像素过大");
            } finally {
                reader.dispose();
            }
        }
    }

    private static DocumentBuilder parser() throws Exception {
        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setAttribute("jdk.xml.maxElementDepth", "96");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        return builder;
    }

    private static void validateContentTypes(Document xml) {
        boolean found = false;
        var types = xml.getDocumentElement().getChildNodes();
        for (int i = 0; i < types.getLength(); i++) {
            if (!(types.item(i) instanceof Element type)) continue;
            String mime = type.getAttribute("ContentType");
            String lower = mime.toLowerCase(Locale.ROOT);
            check(!lower.contains("macro") && !lower.contains("vba") && !lower.contains("activex")
                    && !lower.contains("oleobject"), "模板不得包含宏或嵌入对象");
            if (("/" + MAIN).equals(type.getAttribute("PartName"))) {
                check(!found && DOCX.equals(mime), "只支持普通 DOCX 模板");
                found = true;
            }
        }
        check(found, "模板缺少 DOCX 正文类型");
    }

    private static void validateRelationships(String name, Document xml, Map<String, byte[]> parts) {
        String directory = name.substring(0, name.lastIndexOf("_rels/"));
        boolean main = false;
        var links = xml.getDocumentElement().getChildNodes();
        for (int i = 0; i < links.getLength(); i++) {
            if (!(links.item(i) instanceof Element link)) continue;
            String mode = link.getAttribute("TargetMode");
            String target = link.getAttribute("Target");
            check((mode.isEmpty() || "Internal".equals(mode)) && !target.isBlank() && !target.contains(":")
                    && !target.startsWith("//") && !target.contains("\\") && !target.contains("%"),
                    "模板不得包含外部链接、外链图片或外部资源");
            String path = URI.create("/" + directory).resolve(target).normalize().getPath();
            check(path.startsWith("/") && parts.containsKey(path.substring(1)), "模板引用的内部文件缺失");
            if (PACKAGE_RELS.equals(name) && link.getAttribute("Type").endsWith("/officeDocument")) {
                check(!main && ("/" + MAIN).equals(path), "模板正文引用异常");
                main = true;
            }
        }
        check(!PACKAGE_RELS.equals(name) || main, "模板缺少正文引用");
    }

    private static void validateXml(Document xml) {
        var elements = xml.getElementsByTagName("*");
        for (int i = 0; i < elements.getLength(); i++) {
            var node = (Element) elements.item(i);
            String tag = node.getLocalName();
            check(!BLOCKED.contains(tag) && !node.hasAttribute("src") && !node.hasAttribute("href")
                    && !node.hasAttributeNS("urn:schemas-microsoft-com:office:office", "href"),
                    "模板包含外部引用、动态绑定或嵌入对象");
            if ("instrText".equals(tag) || "fldSimple".equals(tag)) {
                String field = "instrText".equals(tag) ? node.getTextContent() : node.getAttributeNS(node.getNamespaceURI(), "instr");
                check(PAGE_FIELD.matcher(field.strip()).matches(), "模板仅支持页码和总页数域，请移除其他动态域");
            }
        }
    }

    byte[] save() throws Exception {
        var factory = TransformerFactory.newDefaultInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (var part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                Document edited = MAIN.equals(part.getKey()) ? main : headersAndFooters.get(part.getKey());
                if (edited != null) {
                    factory.newTransformer().transform(new DOMSource(edited), new StreamResult(zip));
                } else {
                    zip.write(part.getValue());
                }
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
