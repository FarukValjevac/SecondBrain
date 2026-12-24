package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the sheets of an Excel workbook (.xlsx) in the order of the workbook, each after a line
 * with its name: one line per row, with tabs between the cells. Values are written as stored.
 * {@link ZippedXmlReader} bounds the input.
 */
final class XlsxTextExtractor {
    /** The rest of a longer sheet is left out. Rows without values do not count. */
    static final int MAXIMUM_ROWS_PER_SHEET = 10_000;

    /** The last column of a worksheet is XFD. */
    static final int COLUMNS = 16_384;

    private static final String FOLDER = "xl/";
    private static final String WORKBOOK = FOLDER + "workbook.xml";
    private static final String RELATIONSHIPS = FOLDER + "_rels/workbook.xml.rels";
    private static final String SHARED_STRINGS = FOLDER + "sharedStrings.xml";
    private static final String WORKSHEETS = FOLDER + "worksheets/";

    /** Sheets of these folders show a chart, a dialog or macros and have no rows to read. */
    private static final List<String> OTHER_SHEETS =
            List.of(FOLDER + "chartsheets/", FOLDER + "dialogsheets/", FOLDER + "macrosheets/");

    // Excel writes the second namespace when it saves as "Strict Open XML".
    private static final Set<String> SPREADSHEET =
            Set.of(
                    "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
                    "http://purl.oclc.org/ooxml/spreadsheetml/main");

    private final long maximumContentBytes;
    private final ZippedXmlReader workbook;

    private record Sheet(String name, String relationship) {}

    XlsxTextExtractor(long maximumContentBytes) {
        this.maximumContentBytes = maximumContentBytes;
        workbook = new ZippedXmlReader(maximumContentBytes, Reason.XLSX_UNREADABLE);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> extract(InputStream input) {
        // Password-protected workbooks are not zip archives, so they fail as unreadable.
        var entries = workbook.entries(input, XlsxTextExtractor::isNeeded);
        var sheets = workbook.parse(workbook.entry(entries, WORKBOOK), XlsxTextExtractor::sheets);
        var paths =
                workbook.parse(
                        workbook.entry(entries, RELATIONSHIPS),
                        reader -> OfficeRelationships.paths(reader, FOLDER));
        // A workbook without any text has no table of shared strings.
        var sharedStrings =
                entries.containsKey(SHARED_STRINGS)
                        ? workbook.parse(
                                entries.get(SHARED_STRINGS), XlsxTextExtractor::sharedStrings)
                        : List.<String>of();
        var table = new Table(sharedStrings, maximumContentBytes);
        // References that repeat cannot multiply the text of a small file.
        var visited = new HashSet<String>();
        for (var sheet : sheets) {
            TextLines.checkInterruption();
            var path = paths.get(sheet.relationship());
            if (path != null && OTHER_SHEETS.stream().anyMatch(path::startsWith)) continue;
            var worksheet = workbook.entry(entries, path);
            if (!visited.add(path)) continue;
            table.appendName(sheet.name());
            workbook.parse(
                    worksheet,
                    reader -> {
                        table.appendRows(reader);
                        return null;
                    });
        }
        if (!table.containsValues) throw new TextExtractionException(Reason.EMPTY_TEXT);
        return TextLines.split(table.text);
    }

    private static boolean isNeeded(String name) {
        return name.equals(WORKBOOK)
                || name.equals(RELATIONSHIPS)
                || name.equals(SHARED_STRINGS)
                || (name.startsWith(WORKSHEETS) && name.endsWith(".xml"));
    }

    /** The sheets in the order of the workbook. */
    private static List<Sheet> sheets(XMLStreamReader reader) throws XMLStreamException {
        var sheets = new ArrayList<Sheet>();
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            if (reader.next() != XMLStreamConstants.START_ELEMENT || !isElement(reader, "sheet"))
                continue;
            // More sheets than an archive may have entries cannot all exist.
            if (sheets.size() == ZippedEntries.MAXIMUM_ENTRIES) throw unreadable();
            var name = reader.getAttributeValue(null, "name");
            sheets.add(
                    new Sheet(
                            name == null ? "" : onOneLine(name),
                            OfficeRelationships.identifier(reader)));
        }
        return sheets;
    }

    /** The texts that cells refer to by their position in this table. */
    private static List<String> sharedStrings(XMLStreamReader reader) throws XMLStreamException {
        var strings = new ArrayList<String>();
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            if (reader.next() == XMLStreamConstants.START_ELEMENT && isElement(reader, "si"))
                strings.add(value(reader));
        }
        return strings;
    }

    /**
     * Reads the current cell or shared string up to its end. The result is empty when it holds
     * nothing but white space. Formulas and phonetic hints are not part of the value.
     */
    private static String value(XMLStreamReader reader) throws XMLStreamException {
        var value = new StringBuilder();
        var depth = 1;
        var hintDepth = 0;
        var inValue = false;
        var events = 0;
        while (depth > 0) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    depth++;
                    if (hintDepth == 0 && isElement(reader, "rPh")) hintDepth = depth;
                    inValue = hintDepth == 0 && (isElement(reader, "v") || isElement(reader, "t"));
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    if (depth == hintDepth) hintDepth = 0;
                    depth--;
                    inValue = false;
                }
                case XMLStreamConstants.CHARACTERS -> {
                    if (inValue) value.append(reader.getText());
                }
                default -> {}
            }
        }
        var line = onOneLine(value.toString());
        return line.isBlank() ? "" : line;
    }

    /** Line breaks separate the rows and tabs the cells, so neither may occur in a value. */
    private static String onOneLine(String value) {
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static boolean isElement(XMLStreamReader reader, String name) {
        return ZippedXmlReader.isElement(reader, SPREADSHEET, name);
    }

    private static TextExtractionException unreadable() {
        return new TextExtractionException(Reason.XLSX_UNREADABLE);
    }

    /** The text of one workbook while its sheets are read. */
    private static final class Table {
        private final List<String> sharedStrings;
        private final long maximumLength;
        private final StringBuilder text = new StringBuilder();
        private boolean containsValues;

        Table(List<String> sharedStrings, long maximumLength) {
            this.sharedStrings = sharedStrings;
            this.maximumLength = maximumLength;
        }

        void appendName(String name) {
            append(0, "Sheet: ");
            append(0, name);
            append(0, "\n");
        }

        void appendRows(XMLStreamReader reader) throws XMLStreamException {
            var rows = 0;
            var events = 0;
            while (reader.hasNext() && rows < MAXIMUM_ROWS_PER_SHEET) {
                if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
                if (reader.next() == XMLStreamConstants.START_ELEMENT
                        && isElement(reader, "row")
                        && appendRow(reader)) rows++;
            }
        }

        /** Appends the current row up to its end and tells whether it has any value. */
        private boolean appendRow(XMLStreamReader reader) throws XMLStreamException {
            var column = 0;
            var writtenColumn = 0;
            var events = 0;
            while (true) {
                if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
                var event = reader.next();
                if (event == XMLStreamConstants.END_ELEMENT && isElement(reader, "row")) break;
                if (event != XMLStreamConstants.START_ELEMENT || !isElement(reader, "c")) continue;
                column = column(reader.getAttributeValue(null, "r"), column);
                var isShared = "s".equals(reader.getAttributeValue(null, "t"));
                var value = value(reader);
                if (isShared && !value.isEmpty()) value = sharedString(value);
                if (value.isEmpty()) continue;
                // Empty cells get their tabs only here, so formatted but empty ones cost nothing.
                append(column - Math.max(1, writtenColumn), value);
                writtenColumn = column;
            }
            if (writtenColumn == 0) return false;
            append(0, "\n");
            containsValues = true;
            return true;
        }

        /** The column number in a cell reference such as C5; without one, the next column. */
        private static int column(String reference, int previous) {
            var column = previous + 1;
            if (reference != null) {
                column = 0;
                for (var index = 0; index < reference.length() && column <= COLUMNS; index++) {
                    var letter = reference.charAt(index);
                    if (letter < 'A' || letter > 'Z') break;
                    column = 26 * column + letter - 'A' + 1;
                }
            }
            if (column <= previous || column > COLUMNS) throw unreadable();
            return column;
        }

        private String sharedString(String index) {
            try {
                return sharedStrings.get(Integer.parseInt(index.strip()));
            } catch (NumberFormatException | IndexOutOfBoundsException missing) {
                throw unreadable();
            }
        }

        /**
         * Many cells can share one long string, and a cell in the last column needs a tab for every
         * column before it, so a small file could ask for any amount of text.
         */
        private void append(int tabs, String value) {
            if ((long) text.length() + tabs + value.length() > maximumLength)
                throw new TextExtractionException(Reason.INPUT_TOO_LARGE);
            text.repeat('\t', tabs).append(value);
        }
    }
}
