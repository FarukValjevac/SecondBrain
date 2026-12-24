package dev.secondbrain.documents;

import static dev.secondbrain.documents.EpubFixtures.chapter;
import static dev.secondbrain.documents.EpubFixtures.item;
import static dev.secondbrain.documents.EpubFixtures.reference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.secondbrain.documents.TextExtractionException.Reason;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class EpubTextExtractorTest {
    private static final String ENCRYPTION = "META-INF/encryption.xml";
    private final EpubTextExtractor extractor = new EpubTextExtractor(1024 * 1024);

    @Test
    void readsChaptersInSpineOrderWithABlankLineBetweenThem() throws IOException {
        // The fixture stores the last chapter first.
        var book = EpubFixtures.book("<h1>One</h1>First &amp; 📚", "<p>Two</p>");
        assertThat(extractor.extract(new ByteArrayInputStream(book)))
                .containsExactly(
                        new ExtractedText.Line(1, "One"),
                        new ExtractedText.Line(2, "First & 📚"),
                        new ExtractedText.Line(3, ""),
                        new ExtractedText.Line(4, "Two"));
    }

    @Test
    void readsARepeatedChapterOnce() throws IOException {
        var entries =
                EpubFixtures.entries(
                        item("a", "a.xhtml") + item("b", "b.xhtml") + item("again", "./a.xhtml#x"),
                        reference("a").repeat(3)
                                + reference("b")
                                + reference("again")
                                + reference("a"));
        entries.put("OEBPS/a.xhtml", chapter("A"));
        entries.put("OEBPS/b.xhtml", chapter("B"));
        assertThat(lines(entries)).containsExactly("A", "", "B");
    }

    @ParameterizedTest
    @CsvSource({
        "text/one.xhtml, OEBPS/text/one.xhtml",
        "../one.xhtml, one.xhtml",
        "one.xhtml#part, OEBPS/one.xhtml",
        "caf%C3%A9%20%231+2.xhtml, OEBPS/café #1+2.xhtml",
        "100%.xhtml, OEBPS/100%.xhtml",
        "/one.xhtml, one.xhtml",
        "one, OEBPS/one"
    })
    void resolvesLinksAgainstTheFolderOfThePackageFile(String href, String entry)
            throws IOException {
        var entries = EpubFixtures.entries(item("a", href), reference("a"));
        entries.put(entry, chapter("Found"));
        assertThat(lines(entries)).containsExactly("Found");
    }

    @Test
    void readsAPackageFileInTheRootOfTheArchive() throws IOException {
        assertThat(
                        lines(
                                Map.of(
                                        EpubFixtures.CONTAINER,
                                        EpubFixtures.containerXml("book.opf"),
                                        "book.opf",
                                        EpubFixtures.packageXml(
                                                item("a", "a.html", "text/html"), reference("a")),
                                        "a.html",
                                        chapter("Root"))))
                .containsExactly("Root");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing.xhtml", "../../OEBPS/a.xhtml", "http://example.org/a.xhtml"})
    void rejectsABookWithAMissingChapterWithAFixedReason(String href) throws IOException {
        var entries =
                EpubFixtures.entries(
                        item("a", "a.xhtml") + item("b", href), reference("a") + reference("b"));
        entries.put("OEBPS/a.xhtml", chapter("Private notes"));
        assertFailure(EpubFixtures.zip(entries), Reason.EPUB_UNREADABLE);
    }

    @Test
    void readsPathsUpToTheMaximumLength() throws IOException {
        var folder = "f".repeat(1_000) + "/";
        var longest = "a".repeat(EpubTextExtractor.MAXIMUM_PATH_LENGTH - folder.length());
        assertThat(lines(bookInFolder(folder, longest))).containsExactly("Text");
        assertFailure(
                EpubFixtures.zip(bookInFolder(folder, longest + "a")), Reason.EPUB_UNREADABLE);
    }

    @Test
    void aLongPackagePathDoesNotMultiplyTheWorkPerChapter() throws IOException {
        var manifest = new StringBuilder();
        var spine = new StringBuilder();
        for (var index = 0; index < 5_000; index++) {
            manifest.append(item("c" + index, index + ".xhtml"));
            spine.append(reference("c" + index));
        }
        var path = "./".repeat(32_000) + "content.opf";
        var book =
                EpubFixtures.zip(
                        Map.of(
                                EpubFixtures.CONTAINER,
                                EpubFixtures.containerXml(path),
                                path,
                                EpubFixtures.packageXml(manifest.toString(), spine.toString())));
        var started = System.nanoTime();
        assertFailure(book, Reason.EPUB_UNREADABLE);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void rejectsALongLinkEvenWhenItsChapterExists() throws IOException {
        var entries = EpubFixtures.entries(item("a", "./".repeat(1_000) + "a"), reference("a"));
        entries.put("OEBPS/a", chapter("Text"));
        assertFailure(EpubFixtures.zip(entries), Reason.EPUB_UNREADABLE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsCopyProtectedBooksWhereverTheEntryIs(boolean first) throws IOException {
        var entries = new LinkedHashMap<String, String>();
        if (first) entries.put(ENCRYPTION, "<encryption/>");
        // Protection is reported even when nothing else can be read.
        entries.put(EpubFixtures.CONTAINER, "unreadable");
        if (!first) entries.put(ENCRYPTION, "<encryption/>");
        assertFailure(EpubFixtures.zip(entries), Reason.EPUB_ENCRYPTED);
        assertThat(Reason.EPUB_ENCRYPTED.message()).contains("copy-protected (DRM)");
    }

    @Test
    void rejectsCorruptFilesWithAFixedReason() throws IOException {
        var container = EpubFixtures.containerXml(EpubFixtures.PACKAGE);
        assertFailure(new byte[] {1, 2, 3}, Reason.EPUB_UNREADABLE);
        for (var entries :
                List.of(
                        Map.of("other.xml", "<x/>"),
                        Map.of(EpubFixtures.CONTAINER, "<container>"),
                        Map.of(EpubFixtures.CONTAINER, "<container/>"),
                        Map.of(EpubFixtures.CONTAINER, container),
                        Map.of(EpubFixtures.CONTAINER, container, EpubFixtures.PACKAGE, "<package"),
                        EpubFixtures.entries(item("a", "a.xhtml"), ""),
                        EpubFixtures.entries("", reference("a")),
                        EpubFixtures.entries("<item id=\"a\"/>", reference("a"))))
            assertFailure(EpubFixtures.zip(entries), Reason.EPUB_UNREADABLE);
    }

    @Test
    void rejectsAFileCutOffAtAnyPointWithAFixedReason() throws IOException {
        var book = EpubFixtures.book("Private notes");
        // The archive directory follows the entries and is not needed to read them.
        var end = new String(book, StandardCharsets.ISO_8859_1).indexOf("PK\u0001\u0002") - 32;
        for (var length = 1; length < end; length++)
            assertFailure(Arrays.copyOf(book, length), Reason.EPUB_UNREADABLE);
    }

    @Test
    void refusesEntitiesDeclaredInThePackageFile() throws IOException {
        var entries = EpubFixtures.entries(item("a", "&x;"), reference("a"));
        entries.computeIfPresent(
                EpubFixtures.PACKAGE,
                (name, xml) ->
                        xml.replace(
                                "?><package", "?><!DOCTYPE d [<!ENTITY x \"a.xhtml\">]><package"));
        entries.put("OEBPS/a.xhtml", chapter("Text"));
        assertFailure(EpubFixtures.zip(entries), Reason.EPUB_UNREADABLE);
    }

    @Test
    void skipsSpineItemsThatAreNotHtmlAndChaptersWithoutText() throws IOException {
        var entries =
                EpubFixtures.entries(
                        item("cover", "cover.svg", "image/svg+xml")
                                + item("empty", "empty.xhtml")
                                + item("picture", "picture.xhtml")
                                + item("a", "a.xhtml"),
                        reference("cover")
                                + reference("empty")
                                + reference("picture")
                                + reference("a"));
        entries.put("OEBPS/cover.svg", "<svg><text>Cover</text></svg>");
        entries.put("OEBPS/empty.xhtml", "");
        entries.put("OEBPS/picture.xhtml", chapter("<img src=\"p.png\"/>"));
        entries.put("OEBPS/a.xhtml", chapter("Text"));
        assertThat(lines(entries)).containsExactly("Text");
    }

    @Test
    void ignoresTheManifestOfACollection() throws IOException {
        var entries = EpubFixtures.entries(item("a", "a.xhtml"), reference("a"));
        entries.computeIfPresent(
                EpubFixtures.PACKAGE,
                (name, xml) ->
                        xml.replace(
                                "<metadata/>",
                                "<collection><manifest>"
                                        + item("a", "other.xhtml")
                                        + "</manifest></collection>"));
        entries.put("OEBPS/a.xhtml", chapter("Text"));
        assertThat(lines(entries)).containsExactly("Text");
    }

    @Test
    void keepsTheTextBehindSelfClosedElements() throws IOException {
        assertThat(
                        text(
                                EpubFixtures.book(
                                        "<script src=\"a.js\"/><style/><p>Kept</p>",
                                        "<template/><noscript/><p><![CDATA[1 > 0]]></p>")))
                .containsExactly("Kept", "", "1 > 0");
    }

    @Test
    void leavesOutTheDocumentTypeAndTheTitleOfAChapter() throws IOException {
        var page =
                "<!DOCTYPE html [<!ENTITY D \"&#8212;\">]><html><head><title>ch001.xhtml</title>"
                        + "</head><body><h1>One</h1></body></html>";
        assertThat(text(bookOf(page.getBytes(StandardCharsets.UTF_8)))).containsExactly("One");
    }

    @Test
    void readsUtf8WithAByteOrderMarkAndRejectsOtherEncodings() throws IOException {
        var marked = ("\uFEFF" + chapter("Café")).getBytes(StandardCharsets.UTF_8);
        assertThat(text(bookOf(marked))).containsExactly("Café");
        assertFailure(
                bookOf(chapter("Café").getBytes(StandardCharsets.ISO_8859_1)),
                Reason.INVALID_ENCODING);
        assertFailure(
                bookOf(chapter("Café").getBytes(StandardCharsets.UTF_16)), Reason.INVALID_ENCODING);
    }

    @Test
    void boundsTheDecompressedSizeOfAllChaptersTogether() throws IOException {
        var half = " ".repeat(600 * 1024);
        assertThat(text(EpubFixtures.book("One" + half))).containsExactly("One");
        var book = EpubFixtures.book("One" + half, "Two" + half);
        assertThat(book.length).isLessThan(8 * 1024);
        assertFailure(book, Reason.INPUT_TOO_LARGE);
    }

    @Test
    void picturesDoNotCountTowardsTheSizeOfTheText() throws IOException {
        var entries = EpubFixtures.entries(item("a", "a.xhtml"), reference("a"));
        entries.put("OEBPS/picture.BMP", " ".repeat(2 * 1024 * 1024));
        entries.put("OEBPS/a.xhtml", chapter("Text"));
        assertThat(lines(entries)).containsExactly("Text");
    }

    @Test
    void aBookWithoutTextIsEmpty() throws IOException {
        assertFailure(EpubFixtures.book("<img src=\"p.png\"/>"), Reason.EMPTY_TEXT);
    }

    @Test
    void leavesTheCallerOwnedStreamOpen() throws IOException {
        var closed = new boolean[1];
        var input =
                new ByteArrayInputStream(EpubFixtures.book("Text")) {
                    @Override
                    public void close() {
                        closed[0] = true;
                    }
                };
        extractor.extract(input);
        assertThat(closed[0]).isFalse();
    }

    private static Map<String, String> bookInFolder(String folder, String chapter) {
        return Map.of(
                EpubFixtures.CONTAINER,
                EpubFixtures.containerXml(folder + "book.opf"),
                folder + "book.opf",
                EpubFixtures.packageXml(item("a", chapter), reference("a")),
                folder + chapter,
                chapter("Text"));
    }

    private static byte[] bookOf(byte[] chapter) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        EpubFixtures.entries(item("a", "a.xhtml"), reference("a"))
                .forEach((name, xml) -> entries.put(name, xml.getBytes(StandardCharsets.UTF_8)));
        entries.put("OEBPS/a.xhtml", chapter);
        return EpubFixtures.zipBytes(entries);
    }

    private List<String> lines(Map<String, String> entries) throws IOException {
        return text(EpubFixtures.zip(entries));
    }

    private List<String> text(byte[] book) {
        return extractor.extract(new ByteArrayInputStream(book)).stream()
                .map(ExtractedText.Line::text)
                .toList();
    }

    private void assertFailure(byte[] book, Reason reason) {
        assertThatThrownBy(() -> extractor.extract(new ByteArrayInputStream(book)))
                .isInstanceOfSatisfying(
                        TextExtractionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(reason))
                .hasMessage(reason.message());
    }
}
