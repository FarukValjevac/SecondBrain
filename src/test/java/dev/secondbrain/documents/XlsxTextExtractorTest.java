package dev.secondbrain.documents;

import static dev.secondbrain.documents.PptxFixtures.relationship;
import static dev.secondbrain.documents.XlsxFixtures.inline;
import static dev.secondbrain.documents.XlsxFixtures.number;
import static dev.secondbrain.documents.XlsxFixtures.row;
import static dev.secondbrain.documents.XlsxFixtures.shared;
import static dev.secondbrain.documents.XlsxFixtures.sharedStringsXml;
import static dev.secondbrain.documents.XlsxFixtures.sheet;
import static dev.secondbrain.documents.XlsxFixtures.sheetXml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.secondbrain.documents.TextExtractionException.Reason;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class XlsxTextExtractorTest {
    private static final int BUDGET = 1024 * 1024;
    private static final String FIRST = "xl/worksheets/sheet1.xml";
    private final XlsxTextExtractor extractor = new XlsxTextExtractor(BUDGET);

    @Test
    void readsTwoSheetsWithSharedStringsNumbersAndAnEmptyCell() throws IOException {
        // The fixture stores the last sheet first and gives it the lowest file number.
        var entries =
                XlsxFixtures.entries(
                        row(shared("A1", 0), shared("B1", 1), shared("C1", 2))
                                + row(shared("A2", 3), number("C2", "12.50")),
                        row(shared("A1", 3), number("B1", "-7")));
        entries.put(
                XlsxFixtures.SHARED_STRINGS,
                sharedStringsXml(
                        "<t>Item</t>", "<t>Note</t>", "<t>Price</t>", "<t>Tea &amp; 📚</t>"));
        assertThat(extractor.extract(new ByteArrayInputStream(EpubFixtures.zip(entries))))
                .containsExactly(
                        new ExtractedText.Line(1, "Sheet: Sheet1"),
                        new ExtractedText.Line(2, "Item\tNote\tPrice"),
                        new ExtractedText.Line(3, "Tea & 📚\t\t12.50"),
                        new ExtractedText.Line(4, "Sheet: Sheet2"),
                        new ExtractedText.Line(5, "Tea & 📚\t-7"));
    }

    @Test
    void writesValuesAsStoredAndNoFormulas() throws IOException {
        assertThat(
                        rows(
                                row(
                                        "<c r=\"A1\" s=\"4\"><v>45292</v></c>",
                                        "<c r=\"B1\"><f>SUM(A1:A9)</f><v>1.5E-3</v></c>",
                                        "<c r=\"C1\" t=\"str\"><f>A1&amp;\"x\"</f><v>45292x</v></c>",
                                        "<c r=\"D1\" t=\"b\"><v>1</v></c>",
                                        "<c r=\"E1\" t=\"e\"><v>#DIV/0!</v></c>",
                                        "<c r=\"F1\"><f>NOW()</f></c>",
                                        "<c r=\"G1\" t=\"inlineStr\"><is><t>own</t></is></c>")))
                .containsExactly("45292\t1.5E-3\t45292x\t1\t#DIV/0!\t\town");
    }

    @Test
    void joinsFormattedPartsOfAStringWithoutItsPhoneticHints() throws IOException {
        var item =
                "<r><rPr><b/></rPr><t>東</t></r><r><t>京 </t></r><rPh sb=\"0\" eb=\"2\"><t>hint</t>"
                        + "</rPh><phoneticPr fontId=\"1\"/><r><t>end</t></r>";
        var entries =
                XlsxFixtures.entries(
                        row(shared("A1", 0), "<c t=\"inlineStr\"><is>" + item + "</is></c>"));
        entries.put(XlsxFixtures.SHARED_STRINGS, sharedStringsXml(item));
        assertThat(lines(entries)).containsExactly("Sheet: Sheet1", "東京 end\t東京 end");
    }

    @Test
    void keepsTheColumnOfEveryValue() throws IOException {
        assertThat(
                        rows(
                                row(
                                                inline("a"),
                                                "<c/>",
                                                inline("c"),
                                                number("E1", "5"),
                                                inline("f"))
                                        + row("<c r=\"A2\" s=\"1\"/>", number("B2", "2"))
                                        + row(number("A3", "1"), "<c r=\"XFD3\" s=\"1\"/>")))
                .containsExactly("a\t\tc\t\t5\tf", "\t2", "1");
    }

    @Test
    void placesValuesUpToTheLastColumn() throws IOException {
        assertThat(rows(row(number("Z1", "26"), number("AA1", "27"), number("XFD1", "last"))))
                .containsExactly(
                        "\t".repeat(25)
                                + "26\t27"
                                + "\t".repeat(XlsxTextExtractor.COLUMNS - 27)
                                + "last");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<c r=\"XFE1\"/>",
                "<c r=\"AAAAAAAAAAAAAAAAAAAA1\"/>",
                "<c r=\"XFD1\"/><c/>",
                "<c r=\"1\"/>",
                "<c r=\"\"/>",
                "<c r=\"a1\"/>",
                "<c r=\"B1\"/><c r=\"A1\"/>",
                "<c r=\"B1\"/><c r=\"B1\"/>"
            })
    void rejectsCellsWithoutAUsableColumn(String cells) throws IOException {
        assertFailure(
                XlsxFixtures.workbook(row(number("A1", "1")) + row(cells)), Reason.XLSX_UNREADABLE);
    }

    @Test
    void keepsARowWithTabsAndLineBreaksInItsCellsOnOneLine() throws IOException {
        var entries =
                XlsxFixtures.entries(row(shared("A1", 0), inline("c\td\ne&#13;f"), inline("g")));
        entries.put(XlsxFixtures.SHARED_STRINGS, sharedStringsXml("<t>a\nb&#9;b</t>"));
        assertThat(lines(entries)).containsExactly("Sheet: Sheet1", "a b b\tc d e f\tg");
    }

    @Test
    void keepsTheNameOfASheetOnOneLine() throws IOException {
        var entries =
                XlsxFixtures.listing(
                        sheet("Plan &amp;&#10;Costs", "a"),
                        relationship("a", "worksheets/sheet1.xml"));
        entries.put(FIRST, sheetXml(row(inline("x"))));
        assertThat(lines(entries)).containsExactly("Sheet: Plan & Costs", "x");
    }

    @Test
    void leavesOutRowsWithoutValues() throws IOException {
        assertThat(
                        rows(
                                "<row/>"
                                        + row(inline("one"))
                                        + row("<c r=\"A3\" s=\"1\"/>", inline(" "), "<c><v/></c>")
                                        + row("<c t=\"s\"><v/></c>")
                                        + row(inline("two"))))
                .containsExactly("one", "two");
    }

    @Test
    void readsHiddenAndEmptySheets() throws IOException {
        var entries =
                XlsxFixtures.listing(
                        sheet("Empty", "a")
                                + sheet("Hidden", "b").replace("<sheet", "<sheet state=\"hidden\""),
                        relationship("a", "worksheets/sheet1.xml")
                                + relationship("b", "/xl/worksheets/sheet2.xml"));
        entries.put(FIRST, sheetXml(""));
        entries.put("xl/worksheets/sheet2.xml", sheetXml(row(inline("x"))));
        assertThat(lines(entries)).containsExactly("Sheet: Empty", "Sheet: Hidden", "x");
    }

    @Test
    void skipsSheetsThatAreNoWorksheets() throws IOException {
        var entries =
                XlsxFixtures.listing(
                        sheet("Chart", "a") + sheet("Dialog", "b") + sheet("Data", "c"),
                        relationship("a", "chartsheets/sheet1.xml")
                                + relationship("b", "dialogsheets/sheet1.xml")
                                + relationship("c", "worksheets/sheet1.xml"));
        entries.put("xl/chartsheets/sheet1.xml", "<chartsheet/>");
        entries.put(FIRST, sheetXml(row(inline("x"))));
        assertThat(lines(entries)).containsExactly("Sheet: Data", "x");
    }

    @Test
    void aWorkbookWithoutValuesIsEmpty() throws IOException {
        assertFailure(XlsxFixtures.workbook("", row("<c r=\"A1\"/>")), Reason.EMPTY_TEXT);
        assertFailure(XlsxFixtures.workbook(row(inline(" \n"))), Reason.EMPTY_TEXT);
        assertFailure(XlsxFixtures.workbook(), Reason.EMPTY_TEXT);
    }

    @Test
    void readsRowsUpToTheLimitOfEverySheet() throws IOException {
        var full = row(inline("x")).repeat(XlsxTextExtractor.MAXIMUM_ROWS_PER_SHEET - 1);
        var last = row(inline("last"));
        // Rows without values do not count.
        assertThat(rows(row("<c/>") + full + last))
                .hasSize(XlsxTextExtractor.MAXIMUM_ROWS_PER_SHEET)
                .endsWith("last");
        assertThat(
                        text(
                                XlsxFixtures.workbook(
                                        full + last + row(inline("left out")),
                                        row(inline("next")))))
                .hasSize(XlsxTextExtractor.MAXIMUM_ROWS_PER_SHEET + 3)
                .doesNotContain("left out")
                .endsWith("last", "Sheet: Sheet2", "next");
    }

    @Test
    void readsARepeatedSheetOnce() throws IOException {
        var entries =
                XlsxFixtures.listing(
                        sheet("One", "a") + sheet("Two", "a") + sheet("Three", "again"),
                        relationship("a", "worksheets/sheet1.xml")
                                + relationship("again", "./worksheets/../worksheets/sheet1.xml"));
        entries.put(FIRST, sheetXml(row(inline("x"))));
        assertThat(lines(entries)).containsExactly("Sheet: One", "x");
    }

    @Test
    void readsStrictOpenXmlWorkbooks() throws IOException {
        var entries = XlsxFixtures.entries(row(shared("A1", 0)));
        entries.put(XlsxFixtures.SHARED_STRINGS, sharedStringsXml("<t>Strict</t>"));
        entries.replaceAll(
                (name, xml) ->
                        xml.replaceAll(
                                "http://schemas.openxmlformats.org/(\\w+)/2006/(main|relationships)\"",
                                "http://purl.oclc.org/ooxml/$1/$2\""));
        assertThat(entries.get(FIRST)).contains("http://purl.oclc.org/ooxml/spreadsheetml/main");
        assertThat(lines(entries)).containsExactly("Sheet: Sheet1", "Strict");
    }

    @Test
    void doesNotReadCommentsDrawingsOrStyles() throws IOException {
        var entries = new LinkedHashMap<String, String>();
        for (var name : List.of("comments1.xml", "drawings/drawing1.xml", "styles.xml"))
            // They do not count towards the size limit either.
            entries.put("xl/" + name, sheetXml(row(inline("Private" + " ".repeat(BUDGET)))));
        entries.putAll(XlsxFixtures.entries(row(inline("x"))));
        assertThat(lines(entries)).containsExactly("Sheet: Sheet1", "x");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "-1", "99999999999", "x"})
    void rejectsASharedStringThatDoesNotExist(String index) throws IOException {
        var entries = XlsxFixtures.entries(row("<c t=\"s\"><v>" + index + "</v></c>"));
        assertFailure(EpubFixtures.zip(entries), Reason.XLSX_UNREADABLE);
        entries.put(XlsxFixtures.SHARED_STRINGS, sharedStringsXml("<t>Private notes</t>"));
        assertFailure(EpubFixtures.zip(entries), Reason.XLSX_UNREADABLE);
    }

    @Test
    void rejectsAWorkbookWithAMissingWorksheetWithAFixedReason() throws IOException {
        for (var relationships :
                List.of(
                        "",
                        relationship("b", "worksheets/missing.xml"),
                        relationship("b", "elsewhere/sheet1.xml"),
                        relationship("b", "../../xl/worksheets/sheet1.xml"))) {
            var entries =
                    XlsxFixtures.listing(
                            sheet("A", "a") + sheet("B", "b"),
                            relationship("a", "worksheets/sheet1.xml") + relationships);
            entries.put(FIRST, sheetXml(row(inline("Private notes"))));
            assertFailure(EpubFixtures.zip(entries), Reason.XLSX_UNREADABLE);
        }
    }

    @Test
    void rejectsCorruptFilesWithAFixedReason() throws IOException {
        // Password-protected workbooks and legacy .xls files are not zip archives.
        assertFailure(new byte[] {1, 2, 3}, Reason.XLSX_UNREADABLE);
        var complete = XlsxFixtures.entries(row(shared("A1", 0)));
        complete.put(XlsxFixtures.SHARED_STRINGS, sharedStringsXml("<t>Private notes</t>"));
        for (var name : List.copyOf(complete.keySet())) {
            var missing = new LinkedHashMap<>(complete);
            missing.remove(name);
            assertFailure(EpubFixtures.zip(missing), Reason.XLSX_UNREADABLE);
            var broken = new LinkedHashMap<>(complete);
            broken.computeIfPresent(name, (key, xml) -> xml.substring(0, xml.length() - 5));
            assertFailure(EpubFixtures.zip(broken), Reason.XLSX_UNREADABLE);
        }
        complete.computeIfPresent(
                XlsxFixtures.WORKBOOK, (name, xml) -> xml.replace("r:id=\"rId0\"", ""));
        assertFailure(EpubFixtures.zip(complete), Reason.XLSX_UNREADABLE);
    }

    @Test
    void rejectsAFileCutOffAtAnyPointWithAFixedReason() throws IOException {
        var file = XlsxFixtures.workbook(row(inline("Private notes")));
        // The archive directory follows the entries and is not needed to read them.
        var end = new String(file, StandardCharsets.ISO_8859_1).indexOf("PK\u0001\u0002") - 32;
        for (var length = 1; length < end; length++)
            assertFailure(Arrays.copyOf(file, length), Reason.XLSX_UNREADABLE);
    }

    @Test
    void refusesDeclaredEntities() throws IOException {
        var entries = XlsxFixtures.entries(row(inline("&x;")));
        entries.computeIfPresent(
                FIRST,
                (name, xml) ->
                        xml.replace(
                                "?><worksheet", "?><!DOCTYPE d [<!ENTITY x \"Text\">]><worksheet"));
        assertFailure(EpubFixtures.zip(entries), Reason.XLSX_UNREADABLE);
    }

    @Test
    void refusesMoreSheetsThanAnArchiveMayHaveEntries() throws IOException {
        var entries =
                XlsxFixtures.listing(
                        sheet("A", "a").repeat(ZippedEntries.MAXIMUM_ENTRIES + 1),
                        relationship("a", "worksheets/sheet1.xml"));
        entries.put(FIRST, sheetXml(row(inline("x"))));
        assertFailure(EpubFixtures.zip(entries), Reason.XLSX_UNREADABLE);
    }

    @Test
    void readsAnyNumberOfEscapedCharacters() throws IOException {
        // Formulas are full of them, and the XML reader counts those of the whole file.
        var formula = "&amp;".repeat(150_000);
        assertThat(rows(row("<c><f>" + formula + "</f><v>1</v></c>", inline("a &lt; b"))))
                .containsExactly("1\ta < b");
    }

    @Test
    void boundsTheDecompressedSizeOfAllSheetsTogether() throws IOException {
        var half = " ".repeat(600 * 1024);
        assertThat(rows(row(inline("x" + half)))).containsExactly("x");
        assertFailure(
                XlsxFixtures.workbook(row(inline("x" + half)), row(inline("y" + half))),
                Reason.INPUT_TOO_LARGE);
    }

    @Test
    void boundsTheTextOfASharedStringUsedByManyCells() throws IOException {
        var length = 1024;
        var heading = "Sheet: Sheet1\n".length();
        var fitting = (BUDGET - heading) / (length + 1);
        assertThat(rowsSharingAString(length, fitting)).hasSize(1 + fitting);
        assertThatThrownBy(() -> rowsSharingAString(length, fitting + 1))
                .hasMessage(Reason.INPUT_TOO_LARGE.message());
    }

    private List<String> rowsSharingAString(int length, int rows) throws IOException {
        var entries = XlsxFixtures.entries(row(shared("A1", 0)).repeat(rows));
        entries.put(
                XlsxFixtures.SHARED_STRINGS, sharedStringsXml("<t>" + "x".repeat(length) + "</t>"));
        return lines(entries);
    }

    @Test
    void boundsTheTabsBeforeCellsInTheLastColumn() throws IOException {
        var last = row(number("XFD1", "1"));
        var fitting = BUDGET / (XlsxTextExtractor.COLUMNS + 1);
        assertThat(rows(last.repeat(fitting))).hasSize(fitting);
        assertFailure(XlsxFixtures.workbook(last.repeat(fitting + 1)), Reason.INPUT_TOO_LARGE);
    }

    @Test
    void leavesTheCallerOwnedStreamOpen() throws IOException {
        var closed = new boolean[1];
        var input =
                new ByteArrayInputStream(XlsxFixtures.workbook(row(inline("x")))) {
                    @Override
                    public void close() {
                        closed[0] = true;
                    }
                };
        extractor.extract(input);
        assertThat(closed[0]).isFalse();
    }

    /** The lines of a workbook with one sheet, after the line with its name. */
    private List<String> rows(String rows) throws IOException {
        var lines = text(XlsxFixtures.workbook(rows));
        assertThat(lines).startsWith("Sheet: Sheet1");
        return lines.subList(1, lines.size());
    }

    private List<String> lines(Map<String, String> entries) throws IOException {
        return text(EpubFixtures.zip(entries));
    }

    private List<String> text(byte[] file) {
        return extractor.extract(new ByteArrayInputStream(file)).stream()
                .map(ExtractedText.Line::text)
                .toList();
    }

    private void assertFailure(byte[] file, Reason reason) {
        assertThatThrownBy(() -> extractor.extract(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(
                        TextExtractionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(reason))
                .hasMessage(reason.message());
    }
}
