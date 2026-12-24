package dev.secondbrain.documents;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds minimal Excel workbooks (.xlsx) around made-up sheets. */
final class XlsxFixtures {
    static final String WORKBOOK = "xl/workbook.xml";
    static final String RELATIONSHIPS = "xl/_rels/workbook.xml.rels";
    static final String SHARED_STRINGS = "xl/sharedStrings.xml";
    private static final String FORMATS = "http://schemas.openxmlformats.org/";

    private XlsxFixtures() {}

    /**
     * A complete workbook without shared strings; its sheets are named Sheet1, Sheet2 and so on.
     */
    static byte[] workbook(String... rows) throws IOException {
        return EpubFixtures.zip(entries(rows));
    }

    /**
     * The entries of a complete workbook. The sheets are stored before the files that list them,
     * last sheet first, and their files are numbered in that order.
     */
    static Map<String, String> entries(String... rows) {
        var entries = new LinkedHashMap<String, String>();
        var sheets = new StringBuilder();
        var relationships = new StringBuilder();
        for (var index = rows.length - 1; index >= 0; index--) {
            var file = "worksheets/sheet" + (rows.length - index) + ".xml";
            entries.put("xl/" + file, sheetXml(rows[index]));
            relationships.append(PptxFixtures.relationship("rId" + index, file));
        }
        for (var index = 0; index < rows.length; index++)
            sheets.append(sheet("Sheet" + (index + 1), "rId" + index));
        entries.putAll(listing(sheets.toString(), relationships.toString()));
        return entries;
    }

    /** The files that list the sheets, for tests that add their own sheets. */
    static Map<String, String> listing(String sheets, String relationships) {
        var entries = new LinkedHashMap<String, String>();
        entries.put(
                WORKBOOK,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><workbook"
                        + namespaces()
                        + "><bookViews><workbookView/></bookViews><sheets>"
                        + sheets
                        + "</sheets><definedNames><definedName name=\"Area\">Private</definedName>"
                        + "</definedNames></workbook>");
        entries.put(
                RELATIONSHIPS,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\""
                        + FORMATS
                        + "package/2006/relationships\">"
                        + PptxFixtures.relationship("styles", "styles.xml")
                        + relationships
                        + "</Relationships>");
        return entries;
    }

    static String sheet(String name, String relationship) {
        return "<sheet name=\"%s\" sheetId=\"7\" r:id=\"%s\"/>".formatted(name, relationship);
    }

    static String sheetXml(String rows) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet"
                + namespaces()
                + "><cols><col min=\"1\" max=\"1\"/></cols><sheetData>"
                + rows
                + "</sheetData><headerFooter><oddHeader>Private</oddHeader></headerFooter>"
                + "</worksheet>";
    }

    /** The table of shared strings; every item is the content of one string. */
    static String sharedStringsXml(String... items) {
        var table = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><sst");
        table.append(namespaces()).append('>');
        for (var item : items) table.append("<si>").append(item).append("</si>");
        return table.append("</sst>").toString();
    }

    static String row(String... cells) {
        return "<row>" + String.join("", cells) + "</row>";
    }

    static String number(String reference, String value) {
        return "<c r=\"" + reference + "\"><v>" + value + "</v></c>";
    }

    static String shared(String reference, int index) {
        return "<c r=\"" + reference + "\" t=\"s\"><v>" + index + "</v></c>";
    }

    /** A cell that holds its own text and does not say in which column it is. */
    static String inline(String text) {
        return "<c t=\"inlineStr\"><is><t>" + text + "</t></is></c>";
    }

    private static String namespaces() {
        return " xmlns=\"%1$sspreadsheetml/2006/main\" xmlns:r=\"%1$sofficeDocument/2006/relationships\""
                .formatted(FORMATS);
    }
}
