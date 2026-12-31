package cn.iocoder.yudao.module.reagent.service.bas;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** 只解析固定字段名，不执行表达式。上传和下载共用同一套跨 Word 文本段的替换规则。 */
final class BasDesignationTemplate {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final Pattern TOKEN = Pattern.compile("\\{\\{([^{}]{1,40})}}");
    private static final Map<String, String> FORM_LABELS = Map.of(
            "项目编号:", "项目号", "申办者:", "申办方", "申办者项目号:", "申办方项目号",
            "委托方项目号:", "申办方项目号", "专题负责人:", "专题负责人", "Date日期", "批注人");

    private BasDesignationTemplate() {
    }

    // 将原版 V2/V3 的空白可填写区转为标记，供下载、修改及重新上传。
    static byte[] prepare(byte[] source, List<String> required) throws IOException {
        Set<String> missing = new LinkedHashSet<>(required);
        byte[] result = transform(source, missing, field -> "{{" + field.key + "}}");
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("模板正文缺少必填字段：" + String.join("、", missing));
        }
        return result;
    }

    static byte[] render(byte[] template, Function<BasDesignationField, String> resolve) throws IOException {
        return transform(template, null, resolve);
    }

    private static byte[] transform(byte[] source, Set<String> missing, Function<BasDesignationField, String> resolve)
            throws IOException {
        boolean preparing = missing != null;
        Set<String> parts = new HashSet<>();
        int remainingFields = 500;
        int remaining = 20 * 1024 * 1024;
        var result = new ByteArrayOutputStream();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(source));
             var out = new ZipOutputStream(result)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                if (parts.size() >= 256 || !parts.add(name.toLowerCase(Locale.ROOT)) || name.contains("..")
                        || name.startsWith("/") || name.contains("\\") || name.contains(":")) {
                    throw new IOException("非法 Word 包结构");
                }
                int limit = Math.min(remaining, name.endsWith(".xml") ? 3 * 1024 * 1024 : MAX_BYTES);
                byte[] data = zip.readNBytes(limit + 1);
                if (data.length > limit) {
                    throw new IOException("模板解压后过大");
                }
                remaining -= data.length;
                if (entry.isDirectory()) {
                    continue;
                }
                boolean body = name.equals("word/document.xml");
                boolean story = body || name.matches("word/(header\\d*|footer\\d*|footnotes|endnotes)\\.xml");
                if (story || preparing && (name.endsWith(".xml") || name.endsWith(".rels"))) {
                    Document xml = parse(data);
                    if (preparing) {
                        validatePart(name, xml);
                    }
                    if (story) {
                        remainingFields = fill(xml, body ? missing : null, resolve, remainingFields);
                        data = serialize(xml);
                    }
                } else if (preparing && !name.matches("(?i)(word/media|docProps)/[^/]+\\.(png|jpe?g|gif|bmp|emf|wmf)")) {
                    throw new IllegalArgumentException("模板不能包含宏、嵌入文件或不支持的附件");
                }
                out.putNextEntry(new ZipEntry(name));
                out.write(data);
                out.closeEntry();
            }
        }
        if (!parts.containsAll(List.of("[content_types].xml", "_rels/.rels", "word/document.xml"))) {
            throw new IOException("缺少 Word 主文档");
        }
        return result.toByteArray();
    }

    private static Document parse(byte[] data) throws IOException {
        try {
            var parser = DocumentBuilderFactory.newInstance();
            parser.setNamespaceAware(true);
            parser.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            parser.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "128");
            return parser.newDocumentBuilder().parse(new ByteArrayInputStream(data));
        } catch (Exception e) {
            throw new IOException("模板 XML 无效", e);
        }
    }

    private static byte[] serialize(Document xml) throws IOException {
        try {
            var factory = TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            var output = new ByteArrayOutputStream();
            factory.newTransformer().transform(new DOMSource(xml), new StreamResult(output));
            return output.toByteArray();
        } catch (Exception e) {
            throw new IOException("无法生成任命书", e);
        }
    }

    private static void validatePart(String name, Document xml) {
        NodeList elements = xml.getElementsByTagName("*");
        boolean main = false;
        for (int i = 0; i < elements.getLength(); i++) {
            Element element = (Element) elements.item(i);
            String type = element.getLocalName();
            if ("Relationship".equals(type)) {
                String target = element.getAttribute("Target");
                if ("External".equalsIgnoreCase(element.getAttribute("TargetMode")) || target.contains(":")
                        || target.startsWith("//") || target.contains("\\")) {
                    throw new IllegalArgumentException("请删除模板中的外部链接和外部资源");
                }
                if (name.equals("_rels/.rels") && element.getAttribute("Type").endsWith("/officeDocument")
                        && target.matches("/?word/document\\.xml")) {
                    main = true;
                }
            }
            if ("Override".equals(type) && "/word/document.xml".equals(element.getAttribute("PartName"))
                    && "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"
                    .equals(element.getAttribute("ContentType"))) {
                main = true;
            }
            if ("instrText".equals(type) || "fldSimple".equals(type)) {
                String code = "instrText".equals(type) ? element.getTextContent() : element.getAttributeNS(W, "instr");
                if (!code.isBlank() && !code.strip().matches("(?i)(PAGE|NUMPAGES|SECTIONPAGES)(\\s+\\\\\\*\\s+\\w+)*")) {
                    throw new IllegalArgumentException("模板仅支持普通文本、占位符和页码域");
                }
            }
            if ("altChunk".equals(type) || "object".equals(type) || "control".equals(type)
                    || "dataBinding".equals(type) || "delInstrText".equals(type)) {
                throw new IllegalArgumentException("模板含嵌入对象、动态绑定或未处理的域修订");
            }
        }
        if ((name.equals("[Content_Types].xml") || name.equals("_rels/.rels")) && !main) {
            throw new IllegalArgumentException("请上传标准 DOCX 文档");
        }
    }

    private static int fill(Document doc, Set<String> missing, Function<BasDesignationField, String> resolve, int remaining) {
        var paragraphs = doc.getElementsByTagNameNS(W, "p");
        for (int i = 0; i < paragraphs.getLength(); i++) {
            var paragraph = (Element) paragraphs.item(i);
            var texts = new ArrayList<Element>();
            var line = new StringBuilder();
            var nodes = paragraph.getElementsByTagNameNS(W, "t");
            for (int j = 0; j < nodes.getLength(); j++) {
                var text = (Element) nodes.item(j);
                // 文本框内嵌段落独立处理，避免对写入的业务数据进行二次替换。
                Node ancestor = text.getParentNode();
                while (ancestor != paragraph && !"p".equals(ancestor.getLocalName())) {
                    ancestor = ancestor.getParentNode();
                }
                if (ancestor == paragraph) {
                    texts.add(text);
                    line.append(text.getTextContent());
                }
            }
            String value = line.toString();
            if (missing != null && !value.contains("{{") && markBlankFormField(paragraph, value, missing)) {
                if (--remaining < 0) {
                    throw new IllegalArgumentException("模板标记总数不能超过 500 个");
                }
                continue;
            }
            if (!value.contains("{{") && !value.contains("}}")) {
                continue;
            }
            String rest = TOKEN.matcher(value).replaceAll("");
            if (rest.contains("{{") || rest.contains("}}")) {
                throw new IllegalArgumentException("字段标记不完整，请在同一段落内填写完整标记，如 {{basNo}}");
            }
            // 从后往前替换，保留首个文本段的字体和标记两侧的原文。
            var matches = TOKEN.matcher(value).results().limit(remaining + 1L).toList();
            remaining -= matches.size();
            if (remaining < 0) {
                throw new IllegalArgumentException("模板标记总数不能超过 500 个");
            }
            int index = texts.size();
            int offset = value.length();
            for (int j = matches.size() - 1; j >= 0; j--) {
                var match = matches.get(j);
                var field = BasDesignationField.resolve(match.group(1));
                if (missing != null) {
                    missing.remove(field.key);
                }
                String replacement = resolve.apply(field);
                while (offset >= match.end()) {
                    offset -= texts.get(--index).getTextContent().length();
                }
                String suffix = texts.get(index).getTextContent().substring(match.end() - offset);
                while (offset > match.start()) {
                    texts.get(index).setTextContent("");
                    offset -= texts.get(--index).getTextContent().length();
                }
                var first = texts.get(index);
                String prefix = first.getTextContent().substring(0, match.start() - offset);
                first.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
                first.setTextContent(prefix + replacement + suffix);
            }
        }
        return remaining;
    }

    private static boolean markBlankFormField(Element paragraph, String label, Set<String> missing) {
        if (paragraph.getElementsByTagNameNS(W, "permStart").getLength() != 1) {
            return false;
        }
        String normalized = label.replaceAll("\\s+", "").replace('：', ':');
        String name = FORM_LABELS.entrySet().stream().filter(e -> normalized.endsWith(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        if (name == null) {
            return false;
        }
        boolean editable = false;
        List<Element> blank = new ArrayList<>();
        for (Node node = paragraph.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element element) || !W.equals(element.getNamespaceURI())) {
                continue;
            }
            switch (element.getLocalName()) {
                case "permStart" -> editable = true;
                case "permEnd" -> editable = false;
                case "r" -> {
                    if (editable) {
                        var texts = element.getElementsByTagNameNS(W, "t");
                        for (int i = 0; i < texts.getLength(); i++) {
                            blank.add((Element) texts.item(i));
                        }
                    }
                }
            }
        }
        if (editable || blank.isEmpty() || blank.stream().anyMatch(e -> !e.getTextContent().isBlank())) {
            return false;
        }
        blank.forEach(e -> e.setTextContent(""));
        // V2/V3 空白区混有不同字体的空格，沿用本行标签的格式。已带标记的自定义模板保留其自身样式。
        inheritLabelStyle(paragraph, (Element) blank.get(0).getParentNode());
        String key = BasDesignationField.resolve(name).key;
        blank.get(0).setTextContent(" {{" + key + "}}");
        missing.remove(key);
        return true;
    }

    private static void inheritLabelStyle(Element paragraph, Element target) {
        // 编号等标签在左侧，签名栏的 Date 标签在右侧。
        var runs = paragraph.getElementsByTagNameNS(W, "r");
        for (int i = 0; i < runs.getLength(); i++) {
            Element run = (Element) runs.item(i);
            if (run.getTextContent().isBlank()) {
                continue;
            }
            var style = run.getElementsByTagNameNS(W, "rPr").item(0);
            var previous = target.getElementsByTagNameNS(W, "rPr").item(0);
            if (previous != null) {
                target.removeChild(previous);
            }
            if (style != null) {
                target.insertBefore(style.cloneNode(true), target.getFirstChild());
            }
            return;
        }
    }
}
