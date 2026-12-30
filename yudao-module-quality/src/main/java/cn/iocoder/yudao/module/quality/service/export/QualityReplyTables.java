package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.service.export.QualityTemplateLayout.W;
import static cn.iocoder.yudao.module.quality.service.export.QualityTemplateLayout.W14;

/** 两张回复表各有一行样板，保留用户的列顺序、字体、边框和单元格格式。 */
final class QualityReplyTables {
    private static final List<String> NORMAL = List.of("normalNo", "normalReply");
    private static final List<String> OVERDUE = List.of("overdueNo", "expectedDate", "overdueReason", "overdueReply");
    private final Map<String, Element> markers = new HashMap<>();
    private Row normal;
    private Row overdue;

    static boolean isMarker(String key) {
        return NORMAL.contains(key) || OVERDUE.contains(key);
    }

    boolean enabled() {
        return !markers.isEmpty();
    }

    void register(String key, Element paragraph) {
        check(markers.putIfAbsent(key, paragraph) == null, "{{" + key + "}} 只能出现一次");
    }

    void validate(Element begin, Element end, Element findings) {
        if (!enabled()) return;
        check(begin != null && end != null, "两张回复表需放在 {{#hasFindings}} 和 {{/hasFindings}} 之间");
        normal = sample(NORMAL, findings, end);
        overdue = sample(OVERDUE, findings, end);
        check(normal.source.getParentNode() != overdue.source.getParentNode(), "按期和逾期回复须分为两张表");
    }

    private Row sample(List<String> keys, Element findings, Element end) {
        Element row = null;
        // 记录每个标记在样板行内的段落序号，克隆时不再扫描或解释用户填写的文本。
        Map<Integer, String> slots = new HashMap<>();
        for (String key : keys) {
            Element p = markers.get(key);
            check(p != null, "回复表缺少占位符 {{" + key + "}}");
            Node cell = p.getParentNode();
            check("tc".equals(cell.getLocalName()) && "tr".equals(cell.getParentNode().getLocalName()),
                    "{{" + key + "}} 必须放在表格单元格内");
            Element parent = (Element) cell.getParentNode();
            check(row == null || row == parent, "同一张回复表的占位符必须放在同一行");
            row = parent;
            check(((Element) cell).getElementsByTagNameNS(W, "p").getLength() == 1,
                    "{{" + key + "}} 请单独占用一个单元格");
            var paragraphs = row.getElementsByTagNameNS(W, "p");
            for (int i = 0; i < paragraphs.getLength(); i++) {
                if (paragraphs.item(i) == p) slots.put(i, key);
            }
        }
        check(row.getElementsByTagNameNS(W, "tbl").getLength() == 0, "回复表样板行内不能再嵌套表格");
        check("tbl".equals(row.getParentNode().getLocalName())
                        && (findings.compareDocumentPosition(row) & Node.DOCUMENT_POSITION_FOLLOWING) != 0
                        && (row.compareDocumentPosition(end) & Node.DOCUMENT_POSITION_FOLLOWING) != 0,
                "回复表请放在 {{findings}} 之后、{{/hasFindings}} 之前");
        return new Row(row, slots);
    }

    void expand(ReviewForm form, LocalDate asOf) {
        boolean hasNormal = false;
        boolean hasOverdue = false;
        int index = 0;
        for (var item : form.findings()) {
            String no = String.valueOf(++index);
            if (item.deferred() || item.pastReplyDeadline(form.dueDate(), asOf)) {
                overdue.append(no, item);
                hasOverdue = true;
            } else if (item.answered()) {
                normal.append(no, item);
                hasNormal = true;
            }
        }
        normal.finish(hasNormal);
        overdue.finish(hasOverdue);
    }

    private record Row(Element source, Map<Integer, String> slots) {
        void append(String no, ReviewForm.Finding item) {
            var copy = (Element) source.cloneNode(true);
            clearIds(copy);
            var paragraphs = copy.getElementsByTagNameNS(W, "p");
            for (int i = 0; i < paragraphs.getLength(); i++) {
                var p = (Element) paragraphs.item(i);
                clearIds(p);
                String key = slots.get(i);
                if (key == null) continue;
                String value = item == null ? "NA" : switch (key) {
                    case "normalNo", "overdueNo" -> no;
                    case "expectedDate" -> item.expectedDate();
                    case "overdueReason" -> item.overdueReason();
                    case "normalReply", "overdueReply" -> item.reply();
                    default -> throw new IllegalStateException(key);
                };
                // Word 常把占位符拆到多个 run。继承首段文字的样式，清掉拆分后的残留字符。
                var texts = p.getElementsByTagNameNS(W, "t");
                for (int j = 1; j < texts.getLength(); j++) texts.item(j).setTextContent("");
                QualityPlaceholders.writeLines((Element) texts.item(0), value == null ? "" : value);
            }
            source.getParentNode().insertBefore(copy, source);
        }

        void finish(boolean populated) {
            if (!populated) append(null, null);
            source.getParentNode().removeChild(source);
        }

        private static void clearIds(Element node) {
            node.removeAttributeNS(W14, "paraId");
            node.removeAttributeNS(W14, "textId");
        }
    }
}
