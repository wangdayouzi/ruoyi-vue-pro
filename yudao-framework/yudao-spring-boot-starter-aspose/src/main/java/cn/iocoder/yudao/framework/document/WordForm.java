package cn.iocoder.yudao.framework.document;

import cn.iocoder.yudao.framework.aspose.core.util.WordTemplateUtils;
import com.aspose.words.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 现有 Word 表单的编辑会话。每份文件单独打开，禁止跨请求共享。 */
public final class WordForm {
    private final Document document;
    private Table targetTable;

    private WordForm(Document document) {
        this.document = document;
    }

    public static WordForm open(InputStream input) throws Exception {
        return new WordForm(WordTemplateUtils.load(input));
    }

    public void fill(Map<String, String> fields) throws Exception {
        for (var entry : fields.entrySet()) {
            WordTemplateUtils.replaceText(document, entry.getKey(), entry.getValue());
        }
    }

    public int replace(String expression, String value) throws Exception {
        return document.getRange().replace(Pattern.compile(expression), replacement(value), replaceOptions());
    }

    public int pageCount() throws Exception {
        document.updatePageLayout();
        return document.getPageCount();
    }

    public void writeDocx(OutputStream output) throws Exception {
        document.save(output, SaveFormat.DOCX);
    }

    byte[] nativePdf(boolean refreshFields) throws Exception {
        if (refreshFields) {
            WordTemplateUtils.updateFieldsAndLayout(document);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        WordTemplateUtils.saveAsPdf(document, output);
        return output.toByteArray();
    }

    public static final class InvalidRowException extends Exception {}

    /** 按首行扩展占位单元格，未找到目标表格时返回 false。 */
    public boolean fillTable(String slot, List<String> options) throws Exception {
        targetTable = null;
        for (var node : document.getChildNodes(NodeType.TABLE, true)) {
            Table table = (Table) node;
            if (table.getText().contains(slot)) {
                targetTable = table;
            }
        }
        if (targetTable == null) {
            return false;
        }
        List<Cell> slots = findSlots(targetTable, slot);
        Row prototype = targetTable.getFirstRow();
        Row lastRow = targetTable.getLastRow();
        int perRow = prototype.getCells().getCount();
        if (perRow == 0) {
            throw new InvalidRowException();
        }
        if (slots.size() < options.size()) {
            for (Cell cell : prototype.getCells()) {
                if (!cell.getText().contains(slot)) {
                    throw new InvalidRowException();
                }
            }
        }
        boolean reuseBlankRow = slots.size() < options.size() && lastRow.getText().trim().isEmpty();
        while (slots.size() < options.size()) {
            Row extraRow = (Row) prototype.deepClone(true);
            targetTable.insertBefore(extraRow, lastRow);
            for (int i = 0; i < perRow; i++) {
                slots.add(extraRow.getCells().get(i));
            }
        }
        if (reuseBlankRow) {
            lastRow.remove();
        }
        for (int i = 0; i < slots.size(); i++) {
            slots.get(i).getRange().replace(slot,
                    replacement(i < options.size() ? options.get(i) : ""), replaceOptions());
        }
        return true;
    }

    /** 仅压缩预留的最小行高，允许内容继续撑开行，不截断文字。 */
    public void reduceMinimumRowHeights(double ratio) {
        if (!(ratio > 0 && ratio <= 1)) {
            throw new IllegalArgumentException("行高比例须大于 0 且不超过 1");
        }
        for (var node : document.getChildNodes(NodeType.ROW, true)) {
            var format = ((Row) node).getRowFormat();
            if (format.getHeightRule() == HeightRule.AT_LEAST) {
                format.setHeight(format.getHeight() * ratio);
            }
        }
    }

    public void compactTable() {
        Table table = Objects.requireNonNull(targetTable, "请先填充表格");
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

    private static List<Cell> findSlots(Table table, String slot) {
        List<Cell> slots = new ArrayList<>();
        for (Row row : table.getRows()) {
            for (Cell cell : row.getCells()) {
                if (cell.getText().contains(slot)) {
                    slots.add(cell);
                }
            }
        }
        return slots;
    }

    private static String replacement(String value) {
        return value.replace("&", "&&").replace("\n", "&l");
    }

    private static FindReplaceOptions replaceOptions() {
        FindReplaceOptions options = new FindReplaceOptions();
        options.setMatchCase(true);
        return options;
    }

}
