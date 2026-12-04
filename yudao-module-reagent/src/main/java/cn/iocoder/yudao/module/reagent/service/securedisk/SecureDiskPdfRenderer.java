package cn.iocoder.yudao.module.reagent.service.securedisk;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.SecureDiskFormModels.InstrumentOption;
import com.aspose.words.Document;
import com.aspose.words.FindReplaceOptions;
import com.aspose.words.SaveFormat;
import com.aspose.words.Cell;
import com.aspose.words.NodeType;
import com.aspose.words.Paragraph;
import com.aspose.words.Row;
import com.aspose.words.Run;
import com.aspose.words.Table;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.regex.Pattern;

@Component
public class SecureDiskPdfRenderer {
    static final String OTHER_PREFIX = "Other: ";
    static final List<String> SHANGHAI_INSTRUMENT_ORDER = List.of("EMR", "MSD-001", "MSD-002",
            "FCM", "INF", "QPCR", "TSV", "Flowjo(fcs)", "Flowjo(wsp,excel,pdf)", "CytoFLEX",
            "DPCR", "DESS", "SAS", "SIM", "ESP-001", "Cytek(zip)", "Cytek(pdf,csv)", "LUM");
    private static final String INSTRUMENT_SLOT = "{{ instrument_slot }}";
    private static final Map<String, String> INSTRUMENT_CHECKBOX = Map.ofEntries(
            Map.entry("EMR", "EMR"), Map.entry("MSD-001", "MSD_001"), Map.entry("MSD-002", "MSD_002"),
            Map.entry("FCM", "FCM"), Map.entry("INF", "INF"), Map.entry("QPCR", "QPCR"), Map.entry("TSV", "TSV"),
            Map.entry("Flowjo(fcs)", "Flowjo_fcs"), Map.entry("Flowjo(wsp,excel,pdf)", "Flowjo_wsp"),
            Map.entry("CytoFLEX", "CytoFLEX"), Map.entry("DPCR", "DPCR"), Map.entry("DESS", "DESS"),
            Map.entry("SAS", "SAS"), Map.entry("SIM", "SIM"), Map.entry("ESP-001", "ESP"),
            Map.entry("Cytek(zip)", "Cytek_zip"), Map.entry("Cytek(pdf,csv)", "Cytek_pdfcsv"), Map.entry("LUM", "LUM"));
    public byte[] render(byte[] template, String project, String accounts,
                                 String instrument, String path, List<String> permissions,
                                 List<InstrumentOption> instruments) throws Exception {
        Document document = new Document(new ByteArrayInputStream(template));
        replace(document, token("project_id"), project);
        replace(document, token("user_name"), accounts);
        String pathExpression = "paths | join('\\n')";
        replace(document, token(pathExpression), path);
        replace(document, "SD-A-V2-" + token("form_year") + "-[ \u00a0]*", "SD-A-V2-____-______");

        fillPermissions(document, permissions, "read", "R", 5);
        fillPermissions(document, permissions, "write", "W", 6);
        var options = instrumentOptions(instrument, instruments);
        Table instrumentTable = fillInstrumentTable(document, options);
        if (instrumentTable == null) {
            int dynamic = document.getRange().replace(Pattern.compile(token("instrument_options")),
                    replacement(String.join("　", options)), replaceOptions());
            if (dynamic == 0) {
                fillLegacyInstruments(document, instrument);
            } else if (dynamic != 1) {
                throw invalid("仪器列表占位符只能出现一次");
            }
        } else if (options.size() > 25 && document.getPageCount() > 1) {
            compactInstrumentTable(instrumentTable);
        }
        return savePdf(document);
    }

    static List<String> instrumentOptions(String selected, List<InstrumentOption> instruments) {
        List<String> options = new ArrayList<>();
        boolean matched = false;
        for (InstrumentOption option : instruments) {
            if ("Other".equalsIgnoreCase(option.instrument())) {
                continue;
            }
            boolean checked = option.instrument().equals(selected);
            options.add(instrumentChoice(option.label(), checked));
            matched |= checked;
        }
        String other = matched || "Other".equalsIgnoreCase(selected) ? "Other" :
                selected.startsWith(OTHER_PREFIX) ? selected : OTHER_PREFIX + selected;
        options.add(instrumentChoice(other, !matched));
        return options;
    }

    private static Table fillInstrumentTable(Document document, List<String> options) throws Exception {
        Table instrumentTable = null;
        for (var node : document.getChildNodes(NodeType.TABLE, true)) {
            Table table = (Table) node;
            if (table.getText().contains(INSTRUMENT_SLOT)) {
                instrumentTable = table;
            }
        }
        if (instrumentTable == null) {
            return null;
        }
        List<Cell> slots = instrumentSlots(instrumentTable);
        Row prototype = instrumentTable.getFirstRow();
        Row lastRow = instrumentTable.getLastRow();
        int perRow = prototype.getCells().getCount();
        if (slots.size() < options.size()) {
            for (Cell cell : prototype.getCells()) {
                if (!cell.getText().contains(INSTRUMENT_SLOT)) {
                    throw invalid("仪器表格首行的每个格子都需要仪器占位符");
                }
            }
        }
        boolean reuseBlankRow = slots.size() < options.size() && lastRow.getText().trim().isEmpty();
        while (slots.size() < options.size()) {
            Row extraRow = (Row) prototype.deepClone(true);
            instrumentTable.insertBefore(extraRow, lastRow);
            for (int i = 0; i < perRow; i++) {
                slots.add(extraRow.getCells().get(i));
            }
        }
        if (reuseBlankRow) {
            lastRow.remove();
        }
        for (int i = 0; i < slots.size(); i++) {
            slots.get(i).getRange().replace(INSTRUMENT_SLOT,
                    replacement(i < options.size() ? options.get(i) : ""), replaceOptions());
        }
        return instrumentTable;
    }

    private static void compactInstrumentTable(Table table) {
        for (var node : table.getChildNodes(NodeType.CELL, true)) {
            Cell cell = (Cell) node;
            cell.getCellFormat().setTopPadding(0);
            cell.getCellFormat().setBottomPadding(0);
        }
        for (var node : table.getChildNodes(NodeType.PARAGRAPH, true)) {
            Paragraph paragraph = (Paragraph) node;
            paragraph.getParagraphFormat().setSpaceBefore(0);
            paragraph.getParagraphFormat().setSpaceAfter(0);
            for (Run run : paragraph.getRuns()) {
                run.getFont().setSize(Math.min(run.getFont().getSize(), 8));
            }
        }
    }

    private static List<Cell> instrumentSlots(Table table) {
        List<Cell> slots = new ArrayList<>();
        for (Row row : table.getRows()) {
            for (Cell cell : row.getCells()) {
                if (cell.getText().contains(INSTRUMENT_SLOT)) {
                    slots.add(cell);
                }
            }
        }
        return slots;
    }

    private static String instrumentChoice(String label, boolean selected) {
        return (selected ? "☒" : "☐") + '\u00a0' + label.replace(",", ",\u200b");
    }

    private static void fillLegacyInstruments(Document document, String instrument) throws Exception {
        String selected = INSTRUMENT_CHECKBOX.getOrDefault(instrument, "Other");
        for (String key : INSTRUMENT_CHECKBOX.values()) {
            replace(document, token("is_" + key), key.equals(selected) ? "☒" : "☐");
        }
        replace(document, token("is_Other"), selected.equals("Other") ? "☒" : "☐");
        replace(document, token("other"), selected.equals("Other")
                ? (instrument.startsWith(OTHER_PREFIX) ? instrument.substring(OTHER_PREFIX.length()) : instrument) : "");
    }

    public byte[] renderNingbo(byte[] template, String project, String accounts, String instrument,
                              String path, String permissions) throws Exception {
        Document document = new Document(new ByteArrayInputStream(template));
        replace(document, token("project_id"), project);
        replace(document, token("user_name"), accounts);
        replace(document, token("instrument"), instrument);
        replace(document, token("paths"), path);
        replace(document, token("permissions"), permissions);
        replace(document, token("form_no"), "________________");
        return savePdf(document);
    }

    private byte[] savePdf(Document document) throws Exception {
        document.updatePageLayout();
        if (document.getPageCount() != 1) {
            throw invalid("表单超出一页，请减少目录数量或联系管理员检查模板");
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        document.save(result, SaveFormat.PDF);
        return result.toByteArray();
    }

    private static void fillPermissions(Document document, List<String> permissions,
                                        String key, String label, int count) throws Exception {
        for (int i = 1; i <= count; i++) {
            replace(document, token("is_" + key + "0" + i),
                    permissions.contains(label + i) ? "☒" : "☐");
        }
    }

    private static String token(String expression) {
        return "\\{\\{\\s*" + Pattern.quote(expression) + "\\s*}}";
    }

    private static void replace(Document document, String expression, String value) throws Exception {
        if (document.getRange().replace(Pattern.compile(expression), replacement(value), replaceOptions()) != 1) {
            throw invalid("正式模板缺少必要的填表占位符，或占位符重复");
        }
    }

    private static String replacement(String value) {
        return value.replace("&", "&&").replace("\n", "&l");
    }

    private static FindReplaceOptions replaceOptions() {
        FindReplaceOptions options = new FindReplaceOptions();
        options.setMatchCase(true);
        return options;
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, message);
    }
}
