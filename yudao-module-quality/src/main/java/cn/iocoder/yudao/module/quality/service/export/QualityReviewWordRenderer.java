package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Snapshot;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;
import static cn.iocoder.yudao.module.quality.service.export.QualityTemplateLayout.*;

@Component
public class QualityReviewWordRenderer {
    public static final int MAX_TEMPLATE_BYTES = 5 * 1024 * 1024;
    // 每次更新内置模板都单独保留原件和摘要，已提交的报告仍按原模板版本补生成。
    private static final Map<String, String> TEMPLATE_HASHES = Map.of(
            "tpl3", "5a33b49be8bc4cc6b0c912546d4598596bca5567904765236f835759ebd5c550",
            "tpl3-sh", "71c3995ac318d6d3d0ae1503ab4122a6a039ae7d3603cde548f218956223c3da",
            "tpl2", "1319b231fd832dbae9c5819754368ba8257049b41ba67c827e8031c6d2a2d3f5",
            "tpl2-sh", "aabd94508f462cc144c601baeae1062a48b359afc53f46c389cbbd9e146f033e",
            "tpl1", "edfc93c8c113de7ea57d1e54e73b1d3878ed8ed0f65f04306f685ca873cc94d2",
            "tpl1-sh", "6ce92690b4cd519183c07f762066e7eab21c64b7199a307b2f90ecf70c06ad78",
            "v6", "5b7f75326a068f9cca4331e534c12c825316ced729a0a97aa5ded43f77188e35");

    static boolean isBuiltin(String version) {
        return version != null && TEMPLATE_HASHES.containsKey(version);
    }

    public byte[] defaultTemplate() throws Exception {
        return defaultTemplate(QualityTemplateService.BUILTIN);
    }

    public byte[] defaultTemplate(String version) throws Exception {
        if (!isBuiltin(version)) throw invalidParamException("该报告版本对应的模板不可用，请联系管理员");
        String hash = TEMPLATE_HASHES.get(version);
        var bytes = new ClassPathResource("templates/quality/review/" + version + "/report.docx").getContentAsByteArray();
        check(hash.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))), "内置报告模板校验失败");
        return bytes;
    }

    public void validateTemplate(byte[] bytes) throws Exception {
        QualityPlaceholders.parse(QualityTemplateDocument.read(bytes, true));
    }

    /** 新启用的模板必须完整记录延期信息，旧版仍按首次提交时保留的模板下载。 */
    public void validateUploadTemplate(byte[] bytes) throws Exception {
        QualityPlaceholders.parse(QualityTemplateDocument.read(bytes, true)).requireReplyTables();
    }

    public byte[] render(String templateVersion, Snapshot snapshot, String no) throws Exception {
        return renderTemplate(defaultTemplate(templateVersion), snapshot, no);
    }

    /** 新上传模板必含发现项占位符。历史自定义模板和 v6 的原始版式仍可补生成。 */
    public byte[] renderTemplate(byte[] bytes, Snapshot snapshot, String no) throws Exception {
        return renderTemplate(bytes, snapshot, no, ReviewForm.today());
    }

    byte[] renderTemplate(byte[] bytes, Snapshot snapshot, String no, LocalDate asOf) throws Exception {
        var document = QualityTemplateDocument.read(bytes, false);
        if (QualityPlaceholders.hasMarkers(document)) {
            QualityPlaceholders.parse(document).fill(snapshot, no, asOf);
            return document.save();
        }
        var layout = locate(document.main());
        fillFields(layout, snapshot, no);
        fillFindings(layout, snapshot.form());
        return document.save();
    }

    private static void fillFields(QualityTemplateLayout layout, Snapshot s, String no) {
        ReviewForm f = s.form();
        String items = f.items().stream().map(ReviewForm.Item::content).collect(Collectors.joining("\n"));
        String[] values = {s.baseId(), s.sdName(), no, items, f.reviewDate(), s.qcName(), f.sentDate(), f.dueDate()};
        for (int i = 0; i < values.length; i++) {
            Element p = layout.values().get(i);
            clear(p);
            append(p, values[i]);
        }
        Boolean[] answers = {f.submittedOnTime(), f.reviewedOnTime(), f.pagesMatch(), !f.hasFinding()};
        String[] reasons = {f.submitReason(), f.reviewReason(), f.pagesReason()};
        for (int i = 0; i < answers.length; i++) {
            var noBox = layout.boxes().get(2 * i + 1);
            tick(layout.boxes().get(2 * i), Boolean.TRUE.equals(answers[i]));
            tick(noBox, Boolean.FALSE.equals(answers[i]));
            if (i < reasons.length && Boolean.FALSE.equals(answers[i])) append(paragraph(noBox), reasons[i]);
        }
    }

    private static void fillFindings(QualityTemplateLayout layout, ReviewForm f) {
        var body = layout.body();
        var yes = paragraph(layout.boxes().get(7));
        if (!f.hasFinding()) {
            removeUntil(yes, layout.signatures());
            return;
        }
        removeInstruction(yes);
        int seq = 0;
        boolean legacyReportReply = f.response() != null && ReviewForm.filled(f.response().text());
        for (var finding : f.findings()) {
            var p = copyParagraph(layout.sample());
            clear(p);
            append(p, (++seq) + "．" + finding.description());
            if (!legacyReportReply || seq == f.findings().size()) keepNext(p);
            body.insertBefore(p, layout.sample());
            // 历史版本中保存在报告上的回复只在所有发现项之后展示一次。
            if (legacyReportReply && seq < f.findings().size()) continue;
            String answer = legacyReportReply ? f.response().text() : finding.reply();
            var reply = copyParagraph(layout.response());
            boolean empty = !ReviewForm.filled(answer);
            if (empty) keepNext(reply);
            else append(reply, " " + answer);
            body.insertBefore(reply, layout.sample());
            if (empty) body.insertBefore(copyParagraph(layout.blank()), layout.sample());
        }
        removeUntil(layout.sample(), paragraph(layout.boxes().get(8)));
    }

    private static void removeUntil(Node start, Node end) {
        for (Node current = start; current != end; ) {
            var next = current.getNextSibling();
            current.getParentNode().removeChild(current);
            current = next;
        }
    }

    private static void removeInstruction(Element label) {
        var runs = label.getElementsByTagNameNS(W, "t");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < runs.getLength(); i++) text.append(runs.item(i).getTextContent());
        int hint = text.indexOf("若无发现项");
        if (hint < 0) return;
        int start = Math.max(text.lastIndexOf("（", hint), text.lastIndexOf("(", hint));
        int remaining = start < 0 ? hint : start;
        for (int i = 0; i < runs.getLength(); i++) {
            Node run = runs.item(i);
            String value = run.getTextContent();
            if (remaining < value.length()) run.setTextContent(value.substring(0, remaining));
            remaining = Math.max(0, remaining - value.length());
        }
    }

    private static Element copyParagraph(Element source) {
        Element copy = (Element) source.cloneNode(true);
        copy.removeAttributeNS(W14, "paraId");
        copy.removeAttributeNS(W14, "textId");
        return copy;
    }

    private static void keepNext(Element p) {
        var props = first(p, "pPr");
        if (props == null) {
            props = p.getOwnerDocument().createElementNS(W, "w:pPr");
            p.insertBefore(props, p.getFirstChild());
        }
        if (first(props, "keepNext") == null)
            props.insertBefore(p.getOwnerDocument().createElementNS(W, "w:keepNext"), props.getFirstChild());
    }

    private static void tick(Element control, boolean checked) {
        var state = (Element) control.getElementsByTagNameNS(W14, checked ? "checkedState" : "uncheckedState").item(0);
        ((Element) control.getElementsByTagNameNS(W14, "checked").item(0)).setAttributeNS(W14, "w14:val", checked ? "1" : "0");
        // V6 的 Wingdings 2 0052 用普通字体显示成 R，保留控件定义并为可见文本使用 Unicode。
        boolean symbol = checked && "Wingdings 2".equals(state.getAttributeNS(W14, "font"));
        first(control, "t").setTextContent(symbol ? "☑" :
                Character.toString(Integer.parseInt(state.getAttributeNS(W14, "val"), 16)));
        var fonts = control.getElementsByTagNameNS(W, "rFonts");
        for (int i = 0; i < fonts.getLength(); i++) {
            var font = (Element) fonts.item(i);
            for (String key : List.of("ascii", "hAnsi", "eastAsia", "cs")) {
                font.setAttributeNS(W, "w:" + key, symbol ? "Segoe UI Symbol" : state.getAttributeNS(W14, "font"));
            }
        }
    }

    private static void clear(Element p) {
        for (Node n = p.getLastChild(); n != null; ) {
            Node prev = n.getPreviousSibling();
            if (!"pPr".equals(n.getLocalName())) p.removeChild(n);
            n = prev;
        }
    }

    private static void append(Element p, String value) {
        if (value == null) return;
        var doc = p.getOwnerDocument();
        Element run = doc.createElementNS(W, "w:r");
        Element props = first(p, "pPr");
        if (props != null && first(props, "rPr") != null) run.appendChild(first(props, "rPr").cloneNode(true));
        String[] lines = value.replace("\r", "").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) run.appendChild(doc.createElementNS(W, "w:br"));
            var t = doc.createElementNS(W, "w:t");
            t.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
            t.setTextContent(lines[i]);
            run.appendChild(t);
        }
        p.appendChild(run);
    }
}
