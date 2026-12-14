package cn.iocoder.yudao.module.reagent.service.bas;

import cn.iocoder.yudao.framework.aspose.core.util.WordTemplateUtils;
import com.aspose.words.Document;
import org.springframework.core.io.ClassPathResource;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class BasDesignationTemplate {

    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    private BasDesignationTemplate() {
    }

    static byte[] render(String basNo, String sponsorNo, String director, String manager) throws IOException {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("生物分析部项目编号:", basNo);
        fields.put("委托方项目号:", sponsorNo);
        fields.put("专题负责人:", director);
        fields.put("Date日期", manager);
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (ZipInputStream template = new ZipInputStream(
                new ClassPathResource("templates/bas-designation.docx").getInputStream());
             ZipOutputStream output = new ZipOutputStream(result)) {
            ZipEntry entry;
            while ((entry = template.getNextEntry()) != null) {
                output.putNextEntry(new ZipEntry(entry.getName()));
                if ("word/document.xml".equals(entry.getName())) {
                    fill(template.readAllBytes(), output, fields);
                } else {
                    template.transferTo(output);
                }
                output.closeEntry();
            }
        }
        if (!fields.isEmpty()) {
            throw new IOException("任命书模板缺少字段：" + fields.keySet());
        }
        return result.toByteArray();
    }

    static byte[] toPdf(byte[] word) throws IOException {
        try (ByteArrayInputStream input = new ByteArrayInputStream(word);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Document document = new Document(input);
            WordTemplateUtils.updateFieldsAndLayout(document);
            WordTemplateUtils.saveAsPdf(document, output);
            return output.toByteArray();
        } catch (Exception exception) {
            throw new IOException("无法生成任命书 PDF", exception);
        }
    }

    private static void fill(byte[] source, ZipOutputStream output, Map<String, String> fields)
            throws IOException {
        try {
            DocumentBuilderFactory parser = DocumentBuilderFactory.newInstance();
            parser.setNamespaceAware(true);
            parser.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var document = parser.newDocumentBuilder().parse(new ByteArrayInputStream(source));
            NodeList paragraphs = document.getElementsByTagNameNS(WORD_NS, "p");
            for (int i = 0; i < paragraphs.getLength(); i++) {
                Element paragraph = (Element) paragraphs.item(i);
                NodeList texts = paragraph.getElementsByTagNameNS(WORD_NS, "t");
                StringBuilder label = new StringBuilder();
                for (int j = 0; j < texts.getLength(); j++) {
                    label.append(texts.item(j).getTextContent());
                }
                var field = fields.keySet().stream().filter(label.toString()::contains).findFirst();
                if (field.isPresent()) {
                    setEditableText(paragraph, fields.remove(field.get()));
                }
            }
            TransformerFactory transformer = TransformerFactory.newInstance();
            transformer.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            transformer.newTransformer().transform(new DOMSource(document), new StreamResult(output));
        } catch (Exception e) {
            throw new IOException("无法生成专题负责人的任命书", e);
        }
    }

    private static void setEditableText(Element paragraph, String value) throws IOException {
        boolean inField = false;
        boolean written = false;
        for (Node node = paragraph.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element element) || !WORD_NS.equals(element.getNamespaceURI())) {
                continue;
            }
            switch (element.getLocalName()) {
                case "permStart" -> inField = true;
                case "permEnd" -> inField = false;
                case "r" -> {
                    if (inField) {
                        NodeList texts = element.getElementsByTagNameNS(WORD_NS, "t");
                        for (int i = 0; i < texts.getLength(); i++) {
                            Element text = (Element) texts.item(i);
                            text.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
                            text.setTextContent(written ? "" : " " + value);
                            written = true;
                        }
                    }
                }
                default -> {
                }
            }
        }
        if (!written) {
            throw new IOException("任命书模板缺少可填写区域");
        }
    }
}
