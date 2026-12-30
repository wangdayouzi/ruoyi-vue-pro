package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Snapshot;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.service.export.QualityTemplateLayout.*;

/** 只解释模板原件中的标记。所有业务值直接写入文本节点，不再作为模板解析。 */
final class QualityPlaceholders {
    private static final String BEGIN = "#hasFindings";
    private static final String END = "/hasFindings";
    private static final String FINDINGS = "findings";
    private static final Map<String, String> ALTERNATIVES = Map.of("itemsWithType", "items");
    private static final List<String> REQUIRED = List.of(
            "projectNo", "sdName", "reportNo", "items", "reviewDate", "qcName", "sentDate", "dueDate",
            "submitYes", "submitNo", "submitReason", "reviewYes", "reviewNo", "reviewReason",
            "pagesYes", "pagesNo", "pagesReason", "noFindings", "hasFindings", FINDINGS);
    private static final Pattern TOKEN = Pattern.compile("\\{\\{([#/A-Za-z]+)}}");
    private final Set<String> found = new HashSet<>();
    private final List<Replacement> replacements = new ArrayList<>();
    private final QualityReplyTables tables = new QualityReplyTables();
    private Element begin;
    private Element end;
    private Element findings;

    static boolean hasMarkers(QualityTemplateDocument doc) {
        // 用实际段落文本识别，Word 可能把一个标记拆成若干段格式不同的 run。
        var tokens = doc.main().getElementsByTagNameNS(W, "t");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < tokens.getLength(); i++) text.append(tokens.item(i).getTextContent());
        return text.indexOf("{{findings}}") >= 0;
    }

    static QualityPlaceholders parse(QualityTemplateDocument doc) {
        var result = new QualityPlaceholders();
        result.scan(doc.main(), true);
        var missing = REQUIRED.stream().filter(key -> !result.found.contains(key)).map(key -> "{{" + key + "}}")
                .collect(Collectors.joining("、"));
        check(missing.isEmpty(), "模板正文缺少占位符 " + missing);
        for (Document part : doc.headersAndFooters().values()) result.scan(part, false);
        result.validateSection();
        result.tables.validate(result.begin, result.end, result.findings);
        return result;
    }

    private void scan(Document part, boolean main) {
        for (String tag : List.of("ins", "del", "moveFrom", "moveTo")) {
            check(first(part.getDocumentElement(), tag) == null, "请先在 Word 中接受或拒绝模板中的修订");
        }
        var paragraphs = part.getElementsByTagNameNS(W, "p");
        for (int i = 0; i < paragraphs.getLength(); i++) {
            var p = (Element) paragraphs.item(i);
            var text = new StringBuilder();
            var spans = new ArrayList<Span>();
            collect(p, text, spans);
            if (text.indexOf("{{") < 0 && text.indexOf("}}") < 0) continue;
            var matcher = TOKEN.matcher(text);
            int offset = 0;
            int cursor = 0;
            while (matcher.find()) {
                checkPlain(text.substring(offset, matcher.start()));
                offset = matcher.end();
                String key = matcher.group(1);
                if (QualityReplyTables.isMarker(key)) {
                    check(main && text.toString().strip().equals(matcher.group()),
                            matcher.group() + " 需要在正文表格的单元格内单独占一段");
                    tables.register(key, p);
                    continue;
                }
                if (FINDINGS.equals(key) || BEGIN.equals(key) || END.equals(key)) {
                    check(main && text.toString().strip().equals(matcher.group()),
                            matcher.group() + " 需要在正文或表格单元格内单独占一段");
                    check(found.add(key), matcher.group() + " 只能出现一次");
                    if (FINDINGS.equals(key)) findings = p;
                    else if (BEGIN.equals(key)) begin = p;
                    else end = p;
                    continue;
                }
                String field = ALTERNATIVES.getOrDefault(key, key);
                check(REQUIRED.contains(field) || "platform".equals(key) || "noFindingNA".equals(key),
                        "不支持的占位符 " + matcher.group());
                found.add(field);
                while (spans.get(cursor).end <= matcher.start()) cursor++;
                int start = cursor;
                while (spans.get(cursor).end < matcher.end()) cursor++;
                replacements.add(new Replacement(key, spans.subList(start, cursor + 1),
                        matcher.start() - spans.get(start).start, matcher.end() - spans.get(cursor).start));
            }
            checkPlain(text.substring(offset));
        }
    }

    private static void checkPlain(String text) {
        check(!text.contains("{{") && !text.contains("}}"), "模板占位符格式有误，请检查双花括号、空格和换行");
    }

    private record Span(Element node, int start, int end) {}

    // 仅在同一段落内合并文本。换行、制表位、域和嵌套文本框均不能跨越。
    private static void collect(Node parent, StringBuilder text, List<Span> spans) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element element)) continue;
            if (W.equals(element.getNamespaceURI())) {
                switch (element.getLocalName()) {
                    case "t" -> {
                        int start = text.length();
                        text.append(element.getTextContent());
                        if (text.length() > start) spans.add(new Span(element, start, text.length()));
                        continue;
                    }
                    case "p", "br", "tab", "cr", "fldChar", "instrText", "drawing", "sym" -> {
                        text.append('\uFFFC');
                        continue;
                    }
                    case "pPr", "rPr", "sdtPr" -> { continue; }
                }
            }
            collect(element, text, spans);
        }
    }

    private void validateSection() {
        if (begin == null && end == null) return;
        check(begin != null && end != null && begin.getParentNode() == end.getParentNode(),
                "{{#hasFindings}} 和 {{/hasFindings}} 必须成对放在同一层级");
        boolean inside = false;
        for (Node node = begin.getNextSibling(); node != end; node = node.getNextSibling()) {
            check(node != null, "发现项区段的结束标记应放在开始标记之后");
            if (node == findings || (node.compareDocumentPosition(findings) & Node.DOCUMENT_POSITION_CONTAINED_BY) != 0) {
                inside = true;
            }
        }
        check(inside, "{{findings}} 必须放在发现项区段内");
    }

    void requireReplyTables() {
        // parse 已校验出现过的表格标记是否齐全，额外拒绝完全不含表格标记的旧格式。
        check(tables.enabled(), "请下载新版示例，保留按期回复和逾期回复两张表及全部六个占位符");
    }

    void fill(Snapshot snapshot, String number, LocalDate asOf) {
        ReviewForm form = snapshot.form();
        Map<String, String> values = new HashMap<>();
        values.put("projectNo", snapshot.baseId());
        values.put("reportNo", number);
        values.put("sdName", snapshot.sdName());
        values.put("qcName", snapshot.qcName());
        values.put("platform", snapshot.platformName());
        values.put("items", form.items().stream().map(ReviewForm.Item::content).collect(Collectors.joining("\n")));
        values.put("itemsWithType", form.items().stream().map(item -> {
            String type = switch (item.itemType()) {
                case "REPORT" -> "Report";
                case "FOLDER" -> "Folder";
                case "DTS" -> "DTS";
                default -> "Other";
            };
            return "（" + type + "）" + item.content();
        }).collect(Collectors.joining("\n")));
        values.put("reviewDate", form.reviewDate());
        values.put("sentDate", form.sentDate());
        values.put("dueDate", ReviewForm.filled(form.dueDate()) ? form.dueDate() : "NA");
        values.put("noFindingNA", form.hasFinding() ? "" : "NA");
        question(values, "submit", form.submittedOnTime(), form.submitReason());
        question(values, "review", form.reviewedOnTime(), form.reviewReason());
        question(values, "pages", form.pagesMatch(), form.pagesReason());
        values.put("hasFindings", box(form.hasFinding()));
        values.put("noFindings", box(!form.hasFinding()));
        // 倒序写入，确保同一个文本节点里的多个占位符沿用原始偏移量。
        for (int i = replacements.size() - 1; i >= 0; i--) {
            var replacement = replacements.get(i);
            replacement.write(Objects.toString(values.get(replacement.key), ""));
        }
        if (form.hasFinding()) expandFindings(form, asOf);
        if (begin == null) {
            removeParagraph(findings);
        } else {
            Node parent = begin.getParentNode();
            if (!form.hasFinding()) {
                while (begin.getNextSibling() != end) parent.removeChild(begin.getNextSibling());
            }
            parent.removeChild(begin);
            removeParagraph(end);
        }
    }

    private static String box(boolean yes) {
        return yes ? "☑" : "☐";
    }

    private static void question(Map<String, String> values, String name, Boolean answer, String reason) {
        values.put(name + "Yes", box(Boolean.TRUE.equals(answer)));
        values.put(name + "No", box(Boolean.FALSE.equals(answer)));
        values.put(name + "Reason", Boolean.FALSE.equals(answer) ? reason : "");
    }

    private record Replacement(String key, List<Span> spans, int start, int end) {
        void write(String value) {
            Element first = spans.get(0).node;
            Element last = spans.get(spans.size() - 1).node;
            String prefix = first.getTextContent().substring(0, start);
            String suffix = last.getTextContent().substring(end);
            for (int i = 1; i < spans.size(); i++) setText(spans.get(i).node, "");
            if (first != last) setText(last, suffix);
            writeLines(first, prefix + value + (first == last ? suffix : ""));
        }
    }

    private void expandFindings(ReviewForm form, LocalDate asOf) {
        if (tables.enabled()) {
            int index = 0;
            for (var item : form.findings()) insertLine(++index + "．" + item.description(), false);
            tables.expand(form, asOf);
            removeParagraph(findings);
            return;
        }
        boolean reportReply = form.response() != null && ReviewForm.filled(form.response().text());
        int number = 0;
        for (var item : form.findings()) {
            insertLine(++number + "．" + item.description(), true);
            if (reportReply && number < form.findings().size()) continue;
            String reply = reportReply ? form.response().text() : item.reply();
            boolean empty = !ReviewForm.filled(reply);
            insertLine("Response 回复:" + (empty ? "" : " " + reply), empty);
            if (empty) insertLine("", false);
        }
        if (begin != null) removeParagraph(findings);
    }

    private void insertLine(String value, boolean keepNext) {
        Document doc = findings.getOwnerDocument();
        Element p = doc.createElementNS(W, "w:p");
        Element props = first(findings, "pPr");
        Element style = props == null ? doc.createElementNS(W, "w:pPr") : (Element) props.cloneNode(true);
        if (keepNext && first(style, "keepNext") == null) {
            style.insertBefore(doc.createElementNS(W, "w:keepNext"), style.getFirstChild());
        }
        p.appendChild(style);
        Element run = doc.createElementNS(W, "w:r");
        Element sample = first(findings, "t");
        Element font = first((Element) sample.getParentNode(), "rPr");
        if (font != null) run.appendChild(font.cloneNode(true));
        p.appendChild(run);
        Element t = doc.createElementNS(W, "w:t");
        run.appendChild(t);
        writeLines(t, value);
        findings.getParentNode().insertBefore(p, findings);
    }

    private static void removeParagraph(Element p) {
        Node parent = p.getParentNode();
        parent.removeChild(p);
        // Word 表格单元格必须以段落收尾，包括无发现项、空单元格和嵌套表格。
        if ("tc".equals(parent.getLocalName())) {
            Node last = parent.getLastChild();
            while (last != null && !(last instanceof Element)) last = last.getPreviousSibling();
            if (last == null || !"p".equals(last.getLocalName())) {
                parent.appendChild(p.getOwnerDocument().createElementNS(W, "w:p"));
            }
        }
    }

    static void writeLines(Element t, String value) {
        String[] lines = value.split("\\r\\n|\\r|\\n", -1);
        setText(t, lines[0]);
        if (lines.length == 1) return;
        // 中文正文默认两端对齐，软换行会把短行拉满整个单元格。优先保留模板显式指定的对齐方式。
        alignMultiline(t);
        Node tail = t.getNextSibling();
        for (int i = 1; i < lines.length; i++) {
            var parent = t.getParentNode();
            parent.insertBefore(t.getOwnerDocument().createElementNS(W, "w:br"), tail);
            Element next = t.getOwnerDocument().createElementNS(W, "w:t");
            setText(next, lines[i]);
            parent.insertBefore(next, tail);
        }
    }

    private static void alignMultiline(Element text) {
        Node node = text.getParentNode();
        while (node != null && !"p".equals(node.getLocalName())) node = node.getParentNode();
        if (!(node instanceof Element p)) return;
        Element props = first(p, "pPr");
        if (props == null) {
            props = text.getOwnerDocument().createElementNS(W, "w:pPr");
            p.insertBefore(props, p.getFirstChild());
        }
        if (first(props, "jc") != null) return;
        var align = text.getOwnerDocument().createElementNS(W, "w:jc");
        align.setAttributeNS(W, "w:val", "left");
        props.insertBefore(align, first(props, "rPr"));
    }

    private static void setText(Element node, String value) {
        node.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
        node.setTextContent(value);
    }
}
