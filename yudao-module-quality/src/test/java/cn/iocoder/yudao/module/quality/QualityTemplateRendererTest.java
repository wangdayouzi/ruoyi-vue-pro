package cn.iocoder.yudao.module.quality;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm;
import cn.iocoder.yudao.module.quality.controller.admin.review.vo.ReviewForm.*;
import cn.iocoder.yudao.module.quality.service.export.QualityFileStorage;
import cn.iocoder.yudao.module.quality.service.export.QualityReportFiles;
import cn.iocoder.yudao.module.quality.service.export.QualityReviewWordRenderer;
import cn.iocoder.yudao.module.quality.service.export.QualityTemplateService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.w3c.dom.Document;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class QualityTemplateRendererTest {
    private final QualityReviewWordRenderer renderer = new QualityReviewWordRenderer();
    private static final String BODY = "word/document.xml";
    private static final String HEADER = "word/header1.xml";
    private static final String FOOTER = "word/footer2.xml";
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final ClassPathResource LEGACY = new ClassPathResource("templates/quality/review/v6/report.docx");

    @Test
    void shanghaiKeepsItsFormNumberCategoryAndOnlyFillsEmptyFieldsWithNA() throws Exception {
        var sh = renderer.defaultTemplate("tpl1-sh");
        renderer.validateTemplate(sh);
        var shParts = unpack(sh);
        assertTrue(text(shParts, HEADER).contains("FORM-SOP-BAS-015B"));
        assertTrue(text(shParts, HEADER).contains("2026-09-14"));
        String source = text(shParts, BODY);
        assertTrue(source.contains("10个工作日"));
        assertTrue(text(unpack(renderer.defaultTemplate()), BODY).contains("7个工作日"));
        for (boolean hasFindings : List.of(false, true)) {
            var snapshot = sample(hasFindings);
            var f = snapshot.form();
            var report = unpack(renderer.renderTemplate(sh, snapshot, "SH01-QC-P001"));
            String body = text(report, BODY);
            assertTrue(body.contains("专题主管（流式）"));
            assertTrue(body.contains("（Folder）研究记录本第 2 册"));
            assertTrue(body.contains(f.dueDate()));
            assertFalse(body.contains("{{"));
            assertEquals(hasFindings ? 0 : 2, body.split("NA", -1).length - 1);
            List<Finding> pending = f.findings().stream().map(item -> new Finding(item.findingKey(),
                    item.itemKey(), item.findingType(), item.description())).toList();
            Response assignees = hasFindings ? new Response(true, List.of(1L), null, false, null, null, null, null) : null;
            var blank = new ReviewForm(f.baseId(), f.platformCode(), f.sdUserId(), f.qcUserId(),
                    f.reviewDate(), f.sentDate(), null, f.submittedOnTime(), f.submitReason(),
                    f.reviewedOnTime(), f.reviewReason(), f.pagesMatch(), f.pagesReason(),
                    f.hasFinding(), f.items(), pending, assignees);
            assertEquals("请选择回复截止日期", assertThrows(ServiceException.class, blank::validate).getMessage());
            if (hasFindings) {
                assertEquals("请选择回复截止日期", assertThrows(ServiceException.class, () -> blank.validate(true)).getMessage());
            } else {
                blank.validate(true);
                var bytes = renderer.renderTemplate(sh, snapshot.withForm(blank), "SH01-QC-P001");
                String empty = text(unpack(bytes), BODY);
                assertEquals(3, empty.split("NA", -1).length - 1);
                assertFalse(empty.contains("{{"));
                assertFalse(empty.contains("未完成发现项编号"));
                if (System.getenv("QC_TEST_OUTPUT") != null) {
                    java.nio.file.Files.write(java.nio.file.Path.of(System.getenv("QC_TEST_OUTPUT"),
                            "tpl1-sh-empty.docx"), bytes);
                }
            }
        }
    }

    @Test
    void packagedExampleIsUploadableAndFillsBothBranches() throws Exception {
        var example = renderer.defaultTemplate("tpl1");
        renderer.validateTemplate(example);
        for (boolean found : List.of(true, false)) {
            var snapshot = sample(found);
            var builtIn = unpack(renderer.render("tpl1", snapshot, "SH01-QC-P001"));
            var uploaded = unpack(renderer.renderTemplate(example, snapshot, "SH01-QC-P001"));
            String body = text(builtIn, BODY);
            assertEquals(body, text(uploaded, BODY));
            for (String field : List.of("SH01-QC-P001", "研究记录本第 2 册", "专题主管", "检查人",
                    "2026-12-30", "补交原因", "缺页原因", "签名", "☑", "☐")) {
                assertTrue(body.contains(field), field);
            }
            assertFalse(body.contains("{{"));
            assertFalse(body.contains("}}"));
            assertEquals(found, body.contains("未完成发现项编号"));
            assertEquals(found, body.contains("已补充日期"));
            assertEquals(found, body.contains("缺少签名"));
        }
    }

    @Test
    void currentFormsShareOnlyTheNewFindingsLayout() throws Exception {
        var nb = unpack(renderer.defaultTemplate("tpl3"));
        var sh = unpack(renderer.defaultTemplate("tpl3-sh"));
        var oldSh = unpack(renderer.defaultTemplate("tpl2-sh"));
        assertTrue(text(nb, HEADER).contains("FORM-LB-016B-V6"));
        assertTrue(text(nb, HEADER).contains("2026-12-31"));
        assertArrayEquals(oldSh.get(HEADER), sh.get(HEADER));
        assertTrue(text(sh, HEADER).contains("FORM-SOP-BAS-015B"));
        assertTrue(text(sh, HEADER).contains("2026-09-14"));
        String oldBody = text(oldSh, BODY);
        String shBody = text(sh, BODY);
        String nbBody = text(nb, BODY);
        assertEquals(oldBody.substring(0, oldBody.indexOf("{{findings}}")),
                shBody.substring(0, shBody.indexOf("{{findings}}")));
        String end = "{{/hasFindings}}";
        assertEquals(oldBody.substring(oldBody.indexOf(end)), shBody.substring(shBody.indexOf(end)));
        assertEquals(nbBody.substring(nbBody.indexOf("{{findings}}"), nbBody.indexOf(end)),
                shBody.substring(shBody.indexOf("{{findings}}"), shBody.indexOf(end)));
        assertTrue(shBody.contains("延期完成编号") && shBody.contains("延期理由"));
        assertTrue(shBody.contains("within 10 working days") && nbBody.contains("within 7 working days"));
        assertTrue(QualityTemplateService.requiresDeadline("tpl3"));
        assertFalse(QualityTemplateService.requiresDeadline("tpl3-sh"));
        String shNone = text(unpack(renderer.render("tpl3-sh", sample(false), "SH01-QC-P002")), BODY);
        assertTrue(shNone.contains("专题主管（流式）") && shNone.contains("（Folder）研究记录本第 2 册"));
        assertEquals(2, shNone.split("NA", -1).length - 1);
    }

    @Test
    void groupedTemplatesPreserveNumberingRepliesDeadlinesAndSignatures() throws Exception {
        var original = sample(true);
        var form = original.form();
        var item = form.items().get(0).itemKey();
        var first = form.findings().get(0);
        var late = new Finding(UUID.randomUUID(), item, "OTHER", "分析批原始记录与汇总表不一致",
                "已核实并修正汇总表。", 2L, "项目组", "2027-01-04 09:00:00",
                "2027-01-05", "需核对原始数据", "2027-01-04 09:00:00", null, null);
        var onTime = new Finding(UUID.randomUUID(), item, "OTHER", "原始记录缺少复核签名",
                "已补签并注明日期。", 2L, "项目组", "2027-01-05 08:00:00",
                null, null, "2026-12-30 16:20:00", null, null);
        var pending = new Finding(UUID.randomUUID(), item, "OTHER", "分析仪器编号需要核实",
                null, null, null, null, "2027-01-08", "等待仪器使用记录", null, null, null);
        var open = new Finding(UUID.randomUUID(), item, "OTHER", "待核对实验日期",
                null, null, null, null, null, null, null, "ON_TIME", "不输出此说明");
        var mixed = original.withForm(form.withFindings(List.of(first, late, onTime, pending, open)));
        for (String version : List.of("tpl2", "tpl2-sh", "tpl3", "tpl3-sh")) {
            var template = renderer.defaultTemplate(version);
            renderer.validateTemplate(template);
            byte[] bytes = renderer.render(version, mixed, "SH01-QC-P001");
            saveSample(version + "-mixed.docx", bytes);
            var parts = unpack(bytes);
            var body = text(parts, BODY);
            assertFalse(body.contains("{{") || body.contains("QC 调整说明") || body.contains("不输出此说明"));
            assertFalse(body.contains("未完成发现项编号") || body.contains("均已完成改正"));
            assertTrue(body.contains(version.endsWith("-sh") ? "10个工作日" : "7个工作日"));
            String header = version.startsWith("tpl3") ? "已完成发现项编号" : "按期回复发现项";
            assertTrue(body.indexOf("5．待核对实验日期") < body.indexOf(header));
            assertTrue(body.contains("5．待核对实验日期"));
            var tables = parse(parts, BODY).getElementsByTagNameNS(WORD, "tbl");
            assertEquals(5, tables.getLength());
            assertEquals(List.of(List.of("1", first.reply()), List.of("3", onTime.reply())), rows(tables.item(1)));
            assertEquals(List.of(List.of("2", late.expectedDate(), late.overdueReason(), late.reply()),
                    List.of("4", pending.expectedDate(), pending.overdueReason(), "")), rows(tables.item(2)));
            assertTrue(tables.item(3).getTextContent().contains("SD"));
            assertTrue(tables.item(4).getTextContent().contains("QC"));
            var empty = renderer.render(version, sample(false), "SH01-QC-P002");
            saveSample(version + "-none.docx", empty);
            var none = unpack(empty);
            assertEquals(3, parse(none, BODY).getElementsByTagNameNS(WORD, "tbl").getLength());
            assertFalse(text(none, BODY).contains(header));
            assertFalse(text(none, BODY).contains("{{"));
        }
    }

    private static void saveSample(String filename, byte[] file) throws Exception {
        String output = System.getenv("QC_TEST_OUTPUT");
        if (output != null) java.nio.file.Files.write(java.nio.file.Path.of(output, filename), file);
    }

    private static List<List<String>> rows(org.w3c.dom.Node table) {
        var result = new ArrayList<List<String>>();
        var rows = ((org.w3c.dom.Element) table).getElementsByTagNameNS(WORD, "tr");
        for (int i = 1; i < rows.getLength(); i++) {
            var cells = ((org.w3c.dom.Element) rows.item(i)).getElementsByTagNameNS(WORD, "tc");
            var row = new ArrayList<String>();
            for (int j = 0; j < cells.getLength(); j++) row.add(cells.item(j).getTextContent());
            result.add(row);
        }
        return result;
    }

    @Test
    void groupedTablesKeepEmptyBranchesSplitRunsAndLiteralValues() throws Exception {
        var parts = unpack(renderer.defaultTemplate());
        replace(parts, BODY, "{{overdueReason}}", "{{over</w:t></w:r><w:r><w:t>dueReason}}");
        var custom = pack(parts);
        renderer.validateTemplate(custom);
        var source = sample(true);
        var f = source.form();
        var item = f.items().get(0).itemKey();
        var late = new Finding(UUID.randomUUID(), item, "OTHER", "已回复后调整为逾期", "记录 <复核> & {{expectedDate}}",
                2L, "项目组", "2026-12-29 11:30:00", "2027-01-04", "第一行\n第二行", null, null, null);
        var normal = new Finding(UUID.randomUUID(), item, "OTHER", "逾期后确认已按时答复", "已补充说明",
                2L, "项目组", "2027-01-03 08:00:00", "2027-01-04", "已登记的延期", null, "ON_TIME", "QC 调整");
        for (var finding : List.of(late, normal)) {
            var snapshot = source.withForm(f.withFindings(List.of(finding)));
            var report = unpack(renderer.renderTemplate(custom, snapshot, "SH01-QC-P001"));
            var tables = parse(report, BODY).getElementsByTagNameNS(WORD, "tbl");
            if (finding == late) {
                assertEquals(List.of(List.of("NA", "NA")), rows(tables.item(1)));
                assertEquals(List.of(List.of("1", "2027-01-04", "第一行第二行", late.reply())), rows(tables.item(2)));
                assertEquals(1, ((org.w3c.dom.Element) tables.item(2)).getElementsByTagNameNS(WORD, "br").getLength());
            } else {
                // QC 改判只影响逾期统计，不抹去已登记的计划，也不重复进入已完成表。
                assertFalse(normal.overdue(f.dueDate(), ReviewForm.today()));
                assertEquals(List.of(List.of("NA", "NA")), rows(tables.item(1)));
                assertEquals(List.of(List.of("1", normal.expectedDate(), normal.overdueReason(), normal.reply())),
                        rows(tables.item(2)));
            }
        }
    }

    @Test
    void rejectIncompleteRepeatedOrMisplacedReplyRows() throws Exception {
        for (var value : List.of("", "{{normalReply}}", "说明 {{overdueReason}}")) {
            var parts = unpack(renderer.defaultTemplate());
            replace(parts, BODY, "{{overdueReason}}", value);
            assertRejected(pack(parts));
        }
        var misplaced = unpack(renderer.defaultTemplate());
        replace(misplaced, BODY, "{{normalNo}}", "{{TEMP}}");
        replace(misplaced, BODY, "{{overdueNo}}", "{{normalNo}}");
        replace(misplaced, BODY, "{{TEMP}}", "{{overdueNo}}");
        assertRejected(pack(misplaced));
    }

    // 与原件的表格数量、字段顺序和中文标签无关，且故意让 Word 将一个标记拆到多个 run。
    private static final String CUSTOM_BODY = """
            <w:p><w:r><w:t>上海 {{platform}} [{{reportNo}}]</w:t></w:r></w:p>
            <w:tbl><w:tr>
              <w:tc><w:p><w:r><w:t>截止 {{dueDate}}</w:t></w:r></w:p></w:tc>
              <w:tc><w:p>
                <w:r><w:t>编号[{{pro</w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>jectN</w:t></w:r>
                <w:r><w:t>o}}] {{reportNo}}/{{sdName}}/{{qcName}}</w:t></w:r>
              </w:p></w:tc>
            </w:tr></w:tbl>
            <w:p><w:r><w:t>{{reviewDate}}/{{sentDate}} {{items}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>提交[{{submitYes}}{{submitNo}}]{{submitReason}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>审核[{{reviewYes}}{{reviewNo}}]{{reviewReason}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>页数[{{pagesYes}}{{pagesNo}}]{{pagesReason}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>发现[{{hasFindings}}{{noFindings}}]</w:t></w:r></w:p>
            <w:p><w:r><w:t>{{#hasFindings}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>项目组逐条回复</w:t></w:r></w:p>
            <w:tbl><w:tr><w:tc><w:p><w:r><w:t>{{find</w:t></w:r><w:r><w:t>ings}}</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
            <w:p><w:r><w:t>{{/hasFindings}}</w:t></w:r></w:p>
            <w:p><w:r><w:t>签字区</w:t></w:r></w:p>
            """;

    @Test
    void fillsReorderedFieldsInTablesHeadersAndFootersAndRepeatsRepliesInPlace() throws Exception {
        var custom = pack(customParts(CUSTOM_BODY));
        renderer.validateTemplate(custom);
        for (boolean found : List.of(true, false)) {
            var report = unpack(renderer.renderTemplate(custom, sample(found), "SH01-QC-P001"));
            String body = text(report, BODY);
            assertTrue(body.contains("上海 流式 [SH01-QC-P001]"));
            assertTrue(body.contains("编号[SH01] SH01-QC-P001/专题主管/检查人"));
            assertTrue(body.contains("提交[☐☑]补交原因"));
            assertTrue(body.contains("审核[☑☐]"));
            assertTrue(body.contains("页数[☐☑]缺页原因"));
            assertTrue(body.contains(found ? "发现[☑☐]" : "发现[☐☑]"));
            assertTrue(text(report, HEADER).contains("受控 SH01-QC-P001"));
            assertTrue(text(report, FOOTER).contains("项目 SH01"));
            assertFalse(body.contains("{{"));
            assertTrue(body.endsWith("签字区"));
            assertEquals(found, body.contains("项目组逐条回复"));
            var tables = parse(report, BODY).getElementsByTagNameNS(WORD, "tbl");
            assertEquals(found ? 2 : 1, tables.getLength());
            if (found) {
                String cell = tables.item(1).getTextContent().replaceAll("\\s", "");
                assertTrue(cell.contains("1．缺少日期Response回复:已补充日期2．缺少签名Response回复:"), cell);
                assertFalse(cell.contains("null"));
            }
        }
    }

    @Test
    void insertedValuesAreLiteralAndMultilineEvenWhenTheyLookLikeTokens() throws Exception {
        String simple = CUSTOM_BODY.replace("{{#hasFindings}}", "").replace("{{/hasFindings}}", "");
        var template = pack(customParts(simple));
        renderer.validateTemplate(template);
        var f = sample(true).form();
        var item = new Item(UUID.randomUUID(), "FOLDER", "试验 & <批次>\r\n保留 {{reportNo}}");
        var finding = new Finding(UUID.randomUUID(), item.itemKey(), "OTHER", "问题 {{qcName}}\n第二行",
                "答复 $1 & <确认> {{other}}", 2L, "项目组", "2026-12-24 10:00:00");
        var form = new ReviewForm("SH01", "FLOW", 1L, 2L, f.reviewDate(), f.sentDate(), f.dueDate(),
                true, null, true, null, true, null, true, List.of(item), List.of(finding), null);
        var snapshot = new Snapshot(form, "流式", "{{projectNo}}", "检查人");
        var report = unpack(renderer.renderTemplate(template, snapshot, "SH01-QC-P001"));
        String body = text(report, BODY);
        for (String literal : List.of("试验 & <批次>", "保留 {{reportNo}}", "{{projectNo}}/检查人",
                "问题 {{qcName}}", "第二行", "答复 $1 & <确认> {{other}}")) {
            assertTrue(body.contains(literal), literal);
        }
        assertTrue(parse(report, BODY).getElementsByTagNameNS(WORD, "br").getLength() >= 2);
        assertTrue(parse(report, BODY).getElementsByTagNameNS(WORD, "jc").getLength() >= 2);
    }

    @Test
    void rejectsMissingUnknownOrAmbiguousMarkersBeforeActivation() throws Exception {
        for (String invalid : List.of(
                CUSTOM_BODY.replace("{{reviewDate}}", ""),
                CUSTOM_BODY.replace("{{pagesNo}}", ""),
                CUSTOM_BODY.replace("{{submitReason}}", ""),
                CUSTOM_BODY.replace("签字区", "{{misspelled}}"),
                CUSTOM_BODY.replace("签字区", "{{findings}}"),
                CUSTOM_BODY.replace("{{find", "发现项 {{find"),
                CUSTOM_BODY.replace("{{/hasFindings}}", ""),
                CUSTOM_BODY.replace("{{#hasFindings}}", ""))) {
            assertRejected(pack(customParts(invalid)));
        }
        var badHeader = customParts(CUSTOM_BODY);
        replace(badHeader, HEADER, "{{reportNo}}", "{{reportNumber}}");
        assertRejected(pack(badHeader));
    }

    private Map<String, byte[]> customParts(String body) throws Exception {
        var parts = unpack(LEGACY.getContentAsByteArray());
        String xml = new String(parts.get(BODY), UTF_8);
        int start = xml.indexOf("<w:body>") + "<w:body>".length();
        parts.put(BODY, (xml.substring(0, start) + body + xml.substring(xml.lastIndexOf("<w:sectPr "))).getBytes(UTF_8));
        replace(parts, HEADER, "</w:hdr>", "<w:p><w:r><w:t>受控 {{reportNo}}</w:t></w:r></w:p></w:hdr>");
        replace(parts, FOOTER, "</w:ftr>", "<w:p><w:r><w:t>项目 {{projectNo}}</w:t></w:r></w:p></w:ftr>");
        return parts;
    }

    private static Document parse(Map<String, byte[]> parts, String name) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(parts.get(name)));
    }

    private static String text(Map<String, byte[]> parts, String name) throws Exception {
        var nodes = parse(parts, name).getElementsByTagNameNS(WORD, "t");
        var text = new StringBuilder();
        for (int i = 0; i < nodes.getLength(); i++) text.append(nodes.item(i).getTextContent());
        return text.toString();
    }

    @Test
    void savedTemplateKeepsTenantTextAndFillsBothBranchesDespiteAddedAndRemovedBlankLines() throws Exception {
        var parts = unpack(LEGACY.getContentAsByteArray());
        replace(parts, "word/header1.xml", "QC Study Review Report", "上海公司 QC");
        replace(parts, "word/footer2.xml", "保密", "上海受控文件");
        replace(parts, BODY, "QC Study Review Report", "上海公司 QC Study Review Report");
        replace(parts, BODY, "<w:body>", "<w:body><w:p/><w:p/>");
        replace(parts, BODY, "</w:tbl>", "</w:tbl><w:p/>");
        replace(parts, BODY, "<w:p w14:paraId=\"0824BA67\"", "<w:p/><w:p w14:paraId=\"0824BA67\"");
        String xml = new String(parts.get(BODY), UTF_8);
        int blank = xml.indexOf("<w:p w14:paraId=\"39099EA0\"");
        int next = xml.indexOf("<w:p w14:paraId=\"18182121\"");
        parts.put(BODY, (xml.substring(0, blank) + xml.substring(next)).replace("><", ">\n<").getBytes(UTF_8));
        byte[] custom = pack(parts);
        assertRejected(custom); // 旧版仅用于按原版本生成，不接受重新上传。
        for (boolean hasFindings : List.of(true, false)) {
            var report = unpack(renderer.renderTemplate(custom, sample(hasFindings), "SH01-QC-P001"));
            assertArrayEquals(parts.get("word/header1.xml"), report.get("word/header1.xml"));
            assertArrayEquals(parts.get("word/footer2.xml"), report.get("word/footer2.xml"));
            String body = new String(report.get(BODY), UTF_8);
            for (String value : List.of("上海公司", "SH01-QC-P001", "专题主管", "检查人", "2026-12-30",
                    "研究记录本第 2 册", "补交原因", "缺页原因", "签名", "☑")) {
                assertTrue(body.contains(value), value);
            }
            assertFalse(body.contains("若无发现项"));
            assertEquals(hasFindings, body.contains("1．缺少日期"));
            assertEquals(hasFindings, body.contains("2．缺少签名"));
            assertEquals(hasFindings, body.contains("已补充日期"));
            assertEquals(hasFindings, body.contains("未完成发现项编号"));
            assertEquals(hasFindings ? 2 : 0, body.split("Response", -1).length - 1);
        }
        assertFalse(new String(unpack(LEGACY.getContentAsByteArray()).get(BODY), UTF_8).contains("上海公司"));
    }

    @Test
    void rejectsMisplacedLabelsAndBrokenControls() throws Exception {
        for (var entry : Map.of("报告编号", "截止日期", "否，理由", "是，理由", "项描述", "项示例",
                "回复截止日期", "其他日期", "w14:checkedState", "w14:missingState").entrySet()) {
            var parts = unpack(LEGACY.getContentAsByteArray());
            replace(parts, BODY, entry.getKey(), entry.getValue());
            var invalid = pack(parts);
            assertThrows(ServiceException.class, () -> renderer.renderTemplate(invalid, sample(true), "SH01-QC-P001"));
        }
    }

    @Test
    void rejectsActiveOrExternalContentAndOversizedAttachments() throws Exception {
        assertRejected(new byte[]{1, 2, 3});
        assertRejected(new byte[QualityReviewWordRenderer.MAX_TEMPLATE_BYTES + 1]);
        byte[] original = renderer.defaultTemplate();
        assertRejected(Arrays.copyOf(original, original.length - 22));
        var parts = unpack(renderer.defaultTemplate());
        parts.put("word/media/image1.png", "<svg/>".getBytes(UTF_8));
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        parts.put("word/vbaProject.bin", new byte[]{1});
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        replace(parts, "word/_rels/header1.xml.rels", "Target=\"media/image1.png\"",
                "TargetMode=\"External\" Target=\"https://example.invalid/logo.png\"");
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        replace(parts, "word/footer1.xml", "PAGE  ", "INCLUDEPICTURE  ");
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        replace(parts, BODY, "<w:document ", "<!DOCTYPE document><w:document ");
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        parts.put("word/large.xml", new byte[2 * 1024 * 1024 + 1]);
        assertRejected(pack(parts));
        parts = unpack(renderer.defaultTemplate());
        for (int i = 0; i < 256; i++) parts.put("word/part" + i + ".xml", "<p/>".getBytes(UTF_8));
        assertRejected(pack(parts));
    }

    private void assertRejected(byte[] bytes) {
        var error = assertThrows(ServiceException.class, () -> renderer.validateTemplate(bytes));
        assertFalse(error.getMessage().isBlank());
    }

    @Test
    void newUploadsRequireGroupedRepliesWhileOldTemplatesRemainReadable() throws Exception {
        for (String version : List.of("tpl2", "tpl2-sh", "tpl3", "tpl3-sh")) {
            renderer.validateUploadTemplate(renderer.defaultTemplate(version));
        }
        for (String version : List.of("tpl1", "tpl1-sh")) {
            var old = renderer.defaultTemplate(version);
            assertThrows(ServiceException.class, () -> renderer.validateUploadTemplate(old));
            assertTrue(text(unpack(renderer.renderTemplate(old, sample(true), "SH01-QC-P001")), BODY).contains("已补充日期"));
        }
    }

    @Test
    void deadlineAloneNeverAddsUnregisteredFindingsToWordOrPdf() throws Exception {
        var due = ReviewForm.today().minusDays(2);
        var original = sample(true);
        var form = original.form();
        var open = form.findings().get(1);
        var replied = new Finding(UUID.randomUUID(), open.itemKey(), "OTHER", "已核对记录",
                "核对无误", 2L, "项目组", due.plusDays(1) + " 10:00:00");
        var pending = original.withForm(new ReviewForm("SH01", "FLOW", 1L, 2L, due.minusDays(5).toString(),
                due.minusDays(5).toString(), due.toString(), true, null, true, null, true, null, true,
                form.items(), List.of(open, replied), null));
        assertTrue(open.overdue(due.toString(), ReviewForm.today()));
        var converter = mock(OfficeConverter.class);
        when(converter.toPdf(any(byte[].class), eq("docx"))).thenAnswer(call -> {
            checkUnregisteredTables(call.getArgument(0));
            return "%PDF-test".getBytes(UTF_8);
        });
        var reports = new QualityReportFiles(mock(QualityFileStorage.class), renderer, converter, mock(QualityTemplateService.class));
        try {
            for (String version : List.of("tpl2", "tpl2-sh", "tpl3", "tpl3-sh")) {
                var source = new QualityReportFiles.Source(1, 7, 1, "SH01-QC-P001", version, pending);
                checkUnregisteredTables(reports.get(source, false));
                assertArrayEquals("%PDF-test".getBytes(UTF_8), reports.get(source, true));
            }
        } finally {
            reports.shutdown();
        }
    }

    private static void checkUnregisteredTables(byte[] word) throws Exception {
        var parts = unpack(word);
        assertTrue(text(parts, BODY).contains("1．缺少签名"));
        var tables = parse(parts, BODY).getElementsByTagNameNS(WORD, "tbl");
        assertEquals(List.of(List.of("2", "核对无误")), rows(tables.item(1)));
        assertEquals(List.of(List.of("NA", "NA", "NA", "NA")), rows(tables.item(2)));
    }

    private static Snapshot sample(boolean hasFindings) {
        var item = new Item(UUID.randomUUID(), "FOLDER", "研究记录本第 2 册");
        var findings = List.of(new Finding(UUID.randomUUID(), item.itemKey(), "OTHER", "缺少日期",
                "已补充日期", 2L, "项目组", "2026-12-24 10:00:00"),
                new Finding(UUID.randomUUID(), item.itemKey(), "OTHER", "缺少签名"));
        var form = new ReviewForm("SH01", "FLOW", 1L, 2L, "2026-12-23", "2026-12-23", "2026-12-30",
                false, "补交原因", true, null, false, "缺页原因", hasFindings, List.of(item),
                hasFindings ? findings : List.of(), null);
        return new Snapshot(form, "流式", "专题主管", "检查人");
    }

    private static void replace(Map<String, byte[]> parts, String name, String original, String replacement) {
        String xml = new String(parts.get(name), UTF_8);
        assertTrue(xml.contains(original), original);
        parts.put(name, xml.replace(original, replacement).getBytes(UTF_8));
    }

    private static Map<String, byte[]> unpack(byte[] bytes) throws Exception {
        var result = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry part; (part = zip.getNextEntry()) != null; ) result.put(part.getName(), zip.readAllBytes());
        }
        return result;
    }

    private static byte[] pack(Map<String, byte[]> parts) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
