package cn.iocoder.yudao.module.reagent.service.securedisk;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.reagent.controller.admin.vo.SecureDiskFormModels.InstrumentOption;
import cn.iocoder.yudao.framework.document.OfficeConverter;
import cn.iocoder.yudao.framework.document.WordForm;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class SecureDiskPdfRenderer {
    private final OfficeConverter converter;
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
        WordForm document = WordForm.open(new ByteArrayInputStream(template));
        replace(document, token("project_id"), project);
        replace(document, token("user_name"), accounts);
        String pathExpression = "paths | join('\\n')";
        replace(document, token(pathExpression), path);
        replace(document, "SD-A-V2-" + token("form_year") + "-[ \u00a0]*", "SD-A-V2-____-______");

        fillPermissions(document, permissions, "read", "R", 5);
        fillPermissions(document, permissions, "write", "W", 6);
        var options = instrumentOptions(instrument, instruments);
        boolean filled;
        try {
            filled = document.fillTable(INSTRUMENT_SLOT, options);
        } catch (WordForm.InvalidRowException ex) {
            throw invalid("仪器表格首行的每个格子都需要仪器占位符");
        }
        if (!filled) {
            int dynamic = document.replace(token("instrument_options"), String.join("　", options));
            if (dynamic == 0) {
                fillLegacyInstruments(document, instrument);
            } else if (dynamic != 1) {
                throw invalid("仪器列表占位符只能出现一次");
            }
        }
        return savePdf(document, filled);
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

    private static String instrumentChoice(String label, boolean selected) {
        return (selected ? "☒" : "☐") + '\u00a0' + label.replace(",", ",\u200b");
    }

    private static void fillLegacyInstruments(WordForm document, String instrument) throws Exception {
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
        WordForm document = WordForm.open(new ByteArrayInputStream(template));
        replace(document, token("project_id"), project);
        replace(document, token("user_name"), accounts);
        replace(document, token("instrument"), instrument);
        replace(document, token("paths"), path);
        replace(document, token("permissions"), permissions);
        replace(document, token("form_no"), "________________");
        return savePdf(document, false);
    }

    private byte[] savePdf(WordForm document, boolean canCompact) throws Exception {
        byte[] pdf = converter.toPdf(document);
        int pages = OfficeConverter.pageCount(pdf);
        if (canCompact && pages > 1) {
            document.compactTable();
            document.reduceMinimumRowHeights(0.85);
            pdf = converter.toPdf(document);
            pages = OfficeConverter.pageCount(pdf);
        }
        if (pages != 1) {
            throw invalid("表单超出一页，请减少目录数量或联系管理员检查模板");
        }
        return pdf;
    }

    private static void fillPermissions(WordForm document, List<String> permissions,
                                        String key, String label, int count) throws Exception {
        for (int i = 1; i <= count; i++) {
            replace(document, token("is_" + key + "0" + i),
                    permissions.contains(label + i) ? "☒" : "☐");
        }
    }

    private static String token(String expression) {
        return "\\{\\{\\s*" + Pattern.quote(expression) + "\\s*}}";
    }

    private static void replace(WordForm document, String expression, String value) throws Exception {
        if (document.replace(expression, value) != 1) {
            throw invalid("正式模板缺少必要的填表占位符，或占位符重复");
        }
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, message);
    }
}
