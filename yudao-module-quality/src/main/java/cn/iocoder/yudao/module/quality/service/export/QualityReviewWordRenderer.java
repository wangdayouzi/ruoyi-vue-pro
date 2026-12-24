package cn.iocoder.yudao.module.quality.service.export;

import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.Snapshot;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.*;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.*;

import static cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.check;

/** V6 only. The fingerprint fixes both the layout and the checkbox order. */
@Component
public class QualityReviewWordRenderer {
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String W14="http://schemas.microsoft.com/office/word/2010/wordml";
    private static final String HASH="5b7f75326a068f9cca4331e534c12c825316ced729a0a97aa5ded43f77188e35";

    public byte[] render(String templateVersion, Snapshot s, String no) throws Exception {
        check("v6".equals(templateVersion), "该报告版本对应的模板不可用，请联系管理员");
        var bytes=new ClassPathResource("templates/quality/review/v6/report.docx").getContentAsByteArray();
        check(HASH.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))),"V6 模板校验失败");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(var zin=new ZipInputStream(new ByteArrayInputStream(bytes));var zip=new ZipOutputStream(out)) {
            for(ZipEntry part;(part=zin.getNextEntry())!=null;) {
                zip.putNextEntry(new ZipEntry(part.getName()));
                if ("word/document.xml".equals(part.getName())) write(zin.readAllBytes(),zip,s,no);
                else zin.transferTo(zip);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private void write(byte[] xml,OutputStream out,Snapshot s,String no) throws Exception {
        var factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var doc=factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        Element body=first(doc.getDocumentElement(),"body");
        List<Element> blocks=new ArrayList<>();
        for(Node n=body.getFirstChild();n!=null;n=n.getNextSibling()) if(n instanceof Element e) blocks.add(e);
        NodeList boxes=body.getElementsByTagNameNS(W,"sdt");
        check(boxes.getLength()==10 && blocks.size()==52 && blocks.get(21).getTextContent().contains("发现项描述")
                && blocks.get(46).getTextContent().contains("专题负责人"),"QC 模板结构异常");
        ReviewForm f=s.form();
        String items=f.items().stream().map(ReviewForm.Item::content).collect(Collectors.joining("\n"));
        var rows=blocks.get(3).getElementsByTagNameNS(W,"tr");
        int[] indices={1,2,4,5,6,7,8,9};
        String[] values={s.baseId(),s.sdName(),no,items,f.reviewDate(),s.qcName(),f.sentDate(),f.dueDate()};
        for(int i=0;i<indices.length;i++) {
            Element row=(Element)rows.item(indices[i]);
            var p=first((Element)row.getElementsByTagNameNS(W,"tc").item(1),"p");
            clear(p);
            append(p,values[i]);
        }
        Boolean[] answers={f.submittedOnTime(),f.reviewedOnTime(),f.pagesMatch(),!f.hasFinding()};
        String[] reasons={f.submitReason(),f.reviewReason(),f.pagesReason()};
        for(int i=0;i<answers.length;i++) {
            tick((Element)boxes.item(2*i),Boolean.TRUE.equals(answers[i]));
            tick((Element)boxes.item(2*i+1),Boolean.FALSE.equals(answers[i]));
            if(i<3 && Boolean.FALSE.equals(answers[i])) append(blocks.get(new int[]{9,12,15}[i]),reasons[i]);
        }
        if (!f.hasFinding()) {
            for(int i=18;i<46;i++) body.removeChild(blocks.get(i));
        } else {
            // Drop only the instruction to the form author.
            var label=blocks.get(18).getElementsByTagNameNS(W,"t");
            boolean remove=false;
            for(int i=0;i<label.getLength();i++) {
                Node text=label.item(i);
                String value=text.getTextContent();
                if(remove) text.setTextContent("");
                else if(value.contains("（")) {
                    text.setTextContent(value.substring(0,value.indexOf("（")));
                    remove=true;
                }
            }
            var sample=blocks.get(21);
            int seq=0;
            boolean legacyReportReply=f.response()!=null && ReviewForm.filled(f.response().text());
            for(var finding:f.findings()) {
                var p=(Element)sample.cloneNode(true);
                p.removeAttributeNS(W14,"paraId");
                p.removeAttributeNS(W14,"textId");
                clear(p);
                append(p,(++seq)+"．"+finding.description());
                if(!legacyReportReply || seq==f.findings().size()) keepNext(p);
                body.insertBefore(p,sample);
                // Keep historical downloads faithful to the format used when saved.
                if(legacyReportReply && seq<f.findings().size()) continue;
                String answer=legacyReportReply ? f.response().text() : finding.reply();
                Element reply=copyParagraph(blocks.get(22));
                boolean empty=!ReviewForm.filled(answer);
                if(empty) keepNext(reply);
                else append(reply," "+answer);
                body.insertBefore(reply,sample);
                if(empty) body.insertBefore(copyParagraph(blocks.get(23)),sample);
            }
            for(int i=21;i<40;i++) body.removeChild(blocks.get(i));
        }
        var tf=TransformerFactory.newInstance();
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
        tf.newTransformer().transform(new DOMSource(doc),new StreamResult(out));
    }

    private static Element copyParagraph(Element source) {
        Element copy=(Element)source.cloneNode(true);
        copy.removeAttributeNS(W14,"paraId");
        copy.removeAttributeNS(W14,"textId");
        return copy;
    }

    private static void keepNext(Element p) {
        var props=first(p,"pPr");
        if(props==null) {
            props=p.getOwnerDocument().createElementNS(W,"w:pPr");
            p.insertBefore(props,p.getFirstChild());
        }
        if(first(props,"keepNext")==null)
            props.insertBefore(p.getOwnerDocument().createElementNS(W,"w:keepNext"),props.getFirstChild());
    }

    private static Element first(Element e,String tag) {
        return (Element)e.getElementsByTagNameNS(W,tag).item(0);
    }

    private static void tick(Element control,boolean checked) {
        var state=(Element)control.getElementsByTagNameNS(W14,checked?"checkedState":"uncheckedState").item(0);
        ((Element)control.getElementsByTagNameNS(W14,"checked").item(0)).setAttributeNS(W14,"w14:val",checked?"1":"0");
        // V6 uses Wingdings 2 code 0052. A literal U+0052 prints "R" in Word.
        // Preserve the original control definition and use a Unicode fallback for the visible run.
        boolean symbol=checked && "Wingdings 2".equals(state.getAttributeNS(W14,"font"));
        first(control,"t").setTextContent(symbol ? "☑" :
                Character.toString(Integer.parseInt(state.getAttributeNS(W14,"val"),16)));
        for(String key:List.of("ascii","hAnsi","eastAsia","cs"))
            first(control,"rFonts").setAttributeNS(W,"w:"+key,symbol ? "Segoe UI Symbol" : state.getAttributeNS(W14,"font"));
    }

    private static void clear(Element p) {
        for(Node n=p.getLastChild();n!=null;) {
            Node prev=n.getPreviousSibling();
            if("r".equals(n.getLocalName())) p.removeChild(n);
            n=prev;
        }
    }

    private static void append(Element p,String value) {
        if(value==null) return;
        var doc=p.getOwnerDocument();
        Element run=doc.createElementNS(W,"w:r");
        Element props=first(p,"pPr");
        if(props!=null && first(props,"rPr")!=null) run.appendChild(first(props,"rPr").cloneNode(true));
        String[] lines=value.replace("\r","").split("\n",-1);
        for(int i=0;i<lines.length;i++) {
            if(i>0) run.appendChild(doc.createElementNS(W,"w:br"));
            var t=doc.createElementNS(W,"w:t");
            t.setAttributeNS(XMLConstants.XML_NS_URI,"xml:space","preserve");
            t.setTextContent(lines[i]);
            run.appendChild(t);
        }
        p.appendChild(run);
    }
}
