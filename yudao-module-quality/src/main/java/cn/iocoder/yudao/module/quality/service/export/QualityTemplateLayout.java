package cn.iocoder.yudao.module.quality.service.export;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

/** 按 V6 的字段标题和相邻结构定位。Word 合并文本、拆分文本或增减空行不改变字段含义。 */
record QualityTemplateLayout(Element body, List<Element> values, List<Element> boxes, Element sample,
                             Element response, Element blank, Element signatures) {
    static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    static final String W14 = "http://schemas.microsoft.com/office/word/2010/wordml";
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final String[] ROWS = {"项目信息", "项目编号", "专题负责人", "审核信息",
            "报告编号", "审核内容", "审核日期", "审查员", "发送", "回复截止日期"};
    private static final String[] LABELS = {"是", "否", "是", "否", "是", "否",
            "无发现项", "有发现项", "均已完成改正", "有未完成发现项"};

    static QualityTemplateLayout locate(Document doc) {
        Element body = first(doc.getDocumentElement(), "body");
        check(body != null && "document".equals(doc.getDocumentElement().getLocalName()), "模板缺少 Word 正文");
        for (String tag : List.of("ins", "del", "moveFrom", "moveTo")) {
            check(first(body, tag) == null, "请先在 Word 中接受或拒绝正文中的修订");
        }
        var tables = children(body, "tbl");
        check(tables.size() == 4 && body.getElementsByTagNameNS(W, "tbl").getLength() == 4,
                "请保留 V6 的审核信息表、未完成发现项表及两张签字表");
        List<Element> values = valueParagraphs(tables.get(0));
        checkTable(tables.get(1), 2, "未完成发现项", "预计完成日期");
        checkTable(tables.get(2), 3, "专题负责人", "签名", "日期");
        checkTable(tables.get(3), 3, "审查员", "签名", "日期");

        List<Element> boxes = childrenOfParagraphs(body);
        Element last = tables.get(0);
        String[] questions = {"提交", "审核", "页数", "发现项"};
        for (int i = 0; i < 4; i++) {
            Element yes = paragraph(boxes.get(i * 2));
            check(between(last, yes).contains(questions[i]), "模板第 " + (i + 1) + " 组复选框的问题或位置不符");
            last = paragraph(boxes.get(i * 2 + 1));
        }
        Element sample = null, response = null, blank = null;
        Element corrected = paragraph(boxes.get(8));
        for (Node n = last.getNextSibling(); n != corrected; n = n.getNextSibling()) {
            check(n != null, "发现项位置不符");
            if (!(n instanceof Element p) || !is(p, "p")) continue;
            String label = text(p);
            if (label.isEmpty()) {
                if (response != null && blank == null && first(p, "br") == null) blank = p;
            } else if (sample == null) {
                if (label.contains("发现项描述")) sample = p;
            } else if (response == null && label.contains("回复")) {
                response = p;
            } else {
                check(false, "请保留一组发现项描述和回复样例，样例后仅可留空行");
            }
        }
        check(sample != null && response != null, "缺少 V6 的发现项描述或回复样例");
        check(between(paragraph(boxes.get(9)), tables.get(1)).isEmpty(), "未完成发现项表位置不符");
        check(between(tables.get(1), tables.get(2)).contains("延迟回复"), "缺少延迟回复理由或签字表位置不符");
        if (blank == null) blank = doc.createElementNS(W, "w:p");
        return new QualityTemplateLayout(body, values, boxes, sample, response, blank, tables.get(2));
    }

    private static List<Element> valueParagraphs(Element table) {
        var rows = children(table, "tr");
        check(rows.size() == ROWS.length, "项目及审核信息表应保留 V6 的 10 行");
        List<Element> values = new ArrayList<>();
        for (int i = 0; i < ROWS.length; i++) {
            var cells = children(rows.get(i), "tc");
            boolean header = i == 0 || i == 3;
            check(cells.size() == (header ? 1 : 2) && text(cells.get(0)).contains(ROWS[i]),
                    "模板信息表第 " + (i + 1) + " 行应为“" + ROWS[i] + "”");
            if (header) continue;
            Element cell = cells.get(1);
            var lines = children(cell, "p");
            check(!lines.isEmpty() && text(cell).isEmpty(), "请将“" + ROWS[i] + "”右侧的填写栏留空");
            values.add(lines.get(0));
        }
        return values;
    }

    private static void checkTable(Element table, int width, String... labels) {
        var rows = children(table, "tr");
        check(rows.size() == 2 && rows.stream().allMatch(row -> children(row, "tc").size() == width),
                "“" + labels[0] + "”表行列数与 V6 不符");
        for (int col = 0; col < width; col++) {
            var row = rows.get(width == 3 && col > 0 ? 1 : 0);
            check(text(children(row, "tc").get(col)).contains(labels[col]),
                    "模板表格缺少“" + labels[col] + "”或位置不符");
        }
    }

    private static List<Element> childrenOfParagraphs(Element body) {
        var controls = body.getElementsByTagNameNS(W, "sdt");
        check(controls.getLength() == LABELS.length, "请保留 V6 正文的 10 个复选框");
        List<Element> boxes = new ArrayList<>();
        for (int i = 0; i < LABELS.length; i++) {
            var box = (Element) controls.item(i);
            var p = paragraph(box);
            String error = "第 " + (i + 1) + " 个复选框应为“" + LABELS[i] + "”，请对照 V6 模板";
            check(p.getParentNode() == body && is(p, "p") && children(p, "sdt").size() == 1
                    && text(p).contains(LABELS[i]), error);
            var content = first(box, "sdtContent");
            var checkbox = (Element) box.getElementsByTagNameNS(W14, "checkbox").item(0);
            check(checkbox != null && checkbox.getParentNode() == first(box, "sdtPr")
                    && box.getElementsByTagNameNS(W14, "checkbox").getLength() == 1
                    && checkbox.getElementsByTagNameNS(W14, "checked").getLength() == 1
                    && content != null && first(content, "t") != null && first(content, "rFonts") != null
                    && box.getElementsByTagNameNS(W, "t").getLength() == 1, error);
            if (i >= 8) {
                var checked = (Element) checkbox.getElementsByTagNameNS(W14, "checked").item(0);
                check(List.of("0", "false", "off").contains(checked.getAttributeNS(W14, "val")), "请勿预先勾选发现项改正结果");
            }
            for (String tag : List.of("checkedState", "uncheckedState")) {
                var state = (Element) checkbox.getElementsByTagNameNS(W14, tag).item(0);
                check(state != null && state.getAttributeNS(W14, "val").matches("[0-9a-fA-F]{4}")
                        && !state.getAttributeNS(W14, "font").isBlank(), error);
                int code = Integer.parseInt(state.getAttributeNS(W14, "val"), 16);
                check(code > 0x20 && code <= 0xFFFD && !Character.isSurrogate((char) code), error);
            }
            boxes.add(box);
        }
        return boxes;
    }

    static Element paragraph(Element box) {
        return (Element) box.getParentNode();
    }

    private static String between(Element start, Element end) {
        StringBuilder result = new StringBuilder();
        for (Node n = start.getNextSibling(); n != end; n = n.getNextSibling()) {
            check(n != null, "模板中的表格或复选框顺序不符");
            if (n instanceof Element e) result.append(text(e));
        }
        return result.toString();
    }

    private static String text(Element e) {
        return SPACES.matcher(e.getTextContent()).replaceAll("");
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> result = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && is(e, name)) result.add(e);
        }
        return result;
    }

    private static boolean is(Element element, String name) {
        return W.equals(element.getNamespaceURI()) && name.equals(element.getLocalName());
    }

    static Element first(Element parent, String name) {
        return (Element) parent.getElementsByTagNameNS(W, name).item(0);
    }
}
