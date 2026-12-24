package dev.secondbrain.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.secondbrain.documents.TextExtractionException.Reason;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;

class OdtTextExtractorTest {
    private final OdtTextExtractor extractor = new OdtTextExtractor(1024 * 1024);

    @Test
    void readsHeadingsParagraphsTabsAndBreaksAsNumberedLines() throws IOException {
        var odt =
                OdtFixtures.document(
                        "<text:h text:outline-level=\"1\">Java study</text:h>"
                                + "<text:p>Plain <text:span>and <text:a>linked</text:a></text:span>"
                                + " words</text:p>"
                                + "<text:p/>"
                                + "<text:p>Key<text:tab/>Value</text:p>"
                                + "<text:p>First<text:line-break/>Second &amp; 📚</text:p>");
        assertThat(extractor.extract(new ByteArrayInputStream(odt)))
                .containsExactly(
                        new ExtractedText.Line(1, "Java study"),
                        new ExtractedText.Line(2, "Plain and linked words"),
                        new ExtractedText.Line(3, ""),
                        new ExtractedText.Line(4, "Key\tValue"),
                        new ExtractedText.Line(5, "First"),
                        new ExtractedText.Line(6, "Second & 📚"));
    }

    @Test
    void readsParagraphsInListsSectionsAndTables() throws IOException {
        assertThat(
                        lines(
                                "<text:list><text:list-item><text:p>Item</text:p></text:list-item>"
                                        + "</text:list><text:section><text:p>Section</text:p>"
                                        + "</text:section><table:table><table:table-row>"
                                        + "<table:table-cell><text:p>Cell</text:p>"
                                        + "</table:table-cell></table:table-row></table:table>"))
                .containsExactly("Item", "Section", "Cell");
    }

    @Test
    void collapsesXmlWhiteSpaceAcrossElementsButKeepsNonBreakingSpaces() throws IOException {
        assertThat(
                        lines(
                                "\n  <text:p>\n    One \t two\n    <text:span> three</text:span>\n"
                                        + "  </text:p>\n  <text:p>A\u00a0\u00a0B</text:p>\n"))
                .containsExactly("One two three", "A\u00a0\u00a0B");
    }

    @ParameterizedTest
    @CsvSource({"'', 1", "text:c='3', 3", "text:c='0', 0", "text:c='-4', 0", "text:c='many', 1"})
    void expandsRepeatedSpaces(String count, int spaces) throws IOException {
        assertThat(lines("<text:p>A<text:s " + count + "/>B</text:p>"))
                .containsExactly("A" + " ".repeat(spaces) + "B");
    }

    @Test
    void boundsRepeatedSpacesOverTheWholeDocumentAndStillSeparatesWords() throws IOException {
        var run = "A<text:s text:c=\"2000000000\"/>B";
        var lines = lines(("<text:p>" + run + "</text:p>").repeat(50));
        assertThat(lines).hasSize(50).last().isEqualTo("A B");
        assertThat(lines.stream().mapToLong(String::length).sum())
                .isLessThanOrEqualTo(OdtTextExtractor.MAXIMUM_REPEATED_SPACES + 3 * 50);
    }

    @Test
    void ignoresAnnotationsTrackedChangesNotesAndTextOutsideTheBody() throws IOException {
        var xml =
                OdtFixtures.contentXml(
                        "<office:automatic-styles><text:p>Style</text:p></office:automatic-styles>"
                                + "<office:body><office:text><text:tracked-changes>"
                                + "<text:changed-region><text:deletion><text:p>Deleted</text:p>"
                                + "</text:deletion></text:changed-region></text:tracked-changes>"
                                + "Loose<text:p>Kept <office:annotation><dc:creator>Reviewer"
                                + "</dc:creator><text:p>Remark</text:p></office:annotation>text"
                                + "<text:note><text:note-citation>1</text:note-citation>"
                                + "<text:note-body><text:p>Footnote</text:p></text:note-body>"
                                + "</text:note> here</text:p></office:text>");
        assertThat(text(OdtFixtures.zip(xml))).containsExactly("Kept text here");
    }

    @Test
    void keepsTextBoxesAsTheirOwnLinesAndIgnoresOtherFrames() throws IOException {
        assertThat(
                        lines(
                                "<text:p>Around <draw:frame><svg:title>Title</svg:title>"
                                        + "<draw:text-box><text:p>Box one</text:p><text:p>"
                                        + "<draw:frame><draw:image><text:p>Image</text:p>"
                                        + "</draw:image><svg:desc>Description</svg:desc>"
                                        + "</draw:frame>Caption</text:p></draw:text-box>"
                                        + "<draw:image><text:p>Fallback</text:p></draw:image>"
                                        + "</draw:frame>the box</text:p>"
                                        + "<draw:frame><draw:object><text:p>Object</text:p>"
                                        + "</draw:object></draw:frame><text:p>After</text:p>"))
                .containsExactly("Box one", "Caption", "Around the box", "After");
    }

    @Test
    void ignoresTheTitleAndDescriptionOfAShapeButKeepsItsText() throws IOException {
        assertThat(
                        lines(
                                "<text:p>Around <draw:custom-shape><svg:title>Title</svg:title>"
                                        + "<svg:desc>Description</svg:desc><text:p>Shape</text:p>"
                                        + "</draw:custom-shape>it</text:p>"))
                .containsExactly("Shape", "Around it");
    }

    @Test
    void matchesNamespacesInsteadOfPrefixes() throws IOException {
        var xml =
                "<o:document-content xmlns:o=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\""
                        + " xmlns:t=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\""
                        + " xmlns:text=\"urn:example:other\"><o:body><o:text>"
                        + "<t:p>Kept<t:s t:c=\"2\"/>text</t:p><text:p>Foreign</text:p>"
                        + "</o:text></o:body></o:document-content>";
        assertThat(text(OdtFixtures.zip(xml))).containsExactly("Kept  text");
    }

    @Test
    void rejectsCorruptFilesWithAFixedReason() throws IOException {
        var notZip = new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 1, 2, 3};
        var withoutContent = OdtFixtures.zip("other.xml", new byte[] {1}, ZipEntry.DEFLATED);
        var brokenXml = OdtFixtures.zip("<office:document-content><office:body>");
        for (var bytes : List.of(notZip, withoutContent, brokenXml)) assertUnreadable(bytes);
    }

    @Test
    void rejectsAFileCutOffAtAnyPointWithAFixedReason() throws IOException {
        var odt = OdtFixtures.document("<text:p>Private notes</text:p>");
        // The archive directory follows the content and is not needed to read it.
        var end = new String(odt, StandardCharsets.ISO_8859_1).indexOf("PK\u0001\u0002") - 32;
        for (var length = 1; length < end; length++) assertUnreadable(Arrays.copyOf(odt, length));
    }

    @ParameterizedTest
    @ValueSource(ints = {ZipEntry.STORED, ZipEntry.DEFLATED})
    void rejectsPasswordProtectedContentWithAFixedReason(int method) throws IOException {
        // Password protection keeps the archive and replaces the bytes of its entries.
        var random = new Random(167);
        for (var file = 0; file < 200; file++) {
            var encrypted = new byte[512];
            random.nextBytes(encrypted);
            assertUnreadable(OdtFixtures.zip("content.xml", encrypted, method));
        }
    }

    @Test
    void rejectsAPasswordProtectedPackageWithAFixedReason() throws IOException {
        // Newer files hold the whole encrypted document in one entry, without content.xml.
        assertUnreadable(
                OdtFixtures.zip("encrypted-package", new byte[] {1, 2, 3}, ZipEntry.STORED));
    }

    @Test
    void refusesDtdsSoEntityExpansionAndExternalFilesCannotBeUsed() throws IOException {
        var hostile =
                OdtFixtures.contentXml(
                                "<office:body><office:text><text:p>&x;</text:p></office:text>")
                        .replace(
                                "?><office",
                                "?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><office");
        assertThat(hostile).contains("DOCTYPE");
        assertUnreadable(OdtFixtures.zip(hostile));
    }

    @Test
    void stopsReadingContentThatDecompressesBeyondItsBudget() throws IOException {
        var odt = OdtFixtures.document(" ".repeat(512 * 1024));
        assertThat(odt.length).isLessThan(8 * 1024);
        assertFailure(new OdtTextExtractor(64 * 1024), odt, Reason.INPUT_TOO_LARGE);
    }

    @Test
    void aDocumentWithoutTextIsEmpty() throws IOException {
        assertFailure(extractor, OdtFixtures.document("<text:p/>"), Reason.EMPTY_TEXT);
    }

    @Test
    void reportsAnOriginalThatCannotBeReadAsUnavailable() {
        var broken =
                new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("Private storage detail");
                    }
                };
        assertThatThrownBy(() -> extractor.extract(broken))
                .isInstanceOfSatisfying(
                        TextExtractionException.class,
                        failure ->
                                assertThat(failure.reason()).isEqualTo(Reason.SOURCE_UNAVAILABLE));
    }

    @Test
    void leavesTheCallerOwnedStreamOpen() throws IOException {
        var closed = new boolean[1];
        var input =
                new ByteArrayInputStream(OdtFixtures.document("<text:p>Text</text:p>")) {
                    @Override
                    public void close() {
                        closed[0] = true;
                    }
                };
        extractor.extract(input);
        assertThat(closed[0]).isFalse();
    }

    private List<String> lines(String textXml) throws IOException {
        return text(OdtFixtures.document(textXml));
    }

    private List<String> text(byte[] odt) {
        return extractor.extract(new ByteArrayInputStream(odt)).stream()
                .map(ExtractedText.Line::text)
                .toList();
    }

    private void assertUnreadable(byte[] odt) {
        assertFailure(extractor, odt, Reason.ODT_UNREADABLE);
    }

    private static void assertFailure(OdtTextExtractor extractor, byte[] odt, Reason reason) {
        assertThatThrownBy(() -> extractor.extract(new ByteArrayInputStream(odt)))
                .isInstanceOfSatisfying(
                        TextExtractionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(reason))
                .hasMessage(reason.message());
    }
}
