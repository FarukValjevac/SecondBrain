package dev.secondbrain.documents;

import static dev.secondbrain.documents.PptxFixtures.paragraph;
import static dev.secondbrain.documents.PptxFixtures.relationship;
import static dev.secondbrain.documents.PptxFixtures.slide;
import static dev.secondbrain.documents.PptxFixtures.slideXml;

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

class PptxTextExtractorTest {
    private static final String FIRST = "ppt/slides/slide1.xml";
    private final PptxTextExtractor extractor = new PptxTextExtractor(1024 * 1024);

    @Test
    void readsSlidesInPresentationOrderWithTheirNumbers() throws IOException {
        // The fixture stores the last slide first and gives it the lowest file number.
        var file =
                PptxFixtures.presentation(
                        paragraph("One", "First &amp; 📚"), paragraph("Two"), paragraph("Three"));
        assertThat(extractor.extract(new ByteArrayInputStream(file)))
                .containsExactly(
                        new ExtractedText.Line(1, "Slide 1"),
                        new ExtractedText.Line(2, "One"),
                        new ExtractedText.Line(3, "First & 📚"),
                        new ExtractedText.Line(4, "Slide 2"),
                        new ExtractedText.Line(5, "Two"),
                        new ExtractedText.Line(6, "Slide 3"),
                        new ExtractedText.Line(7, "Three"));
    }

    @Test
    void joinsTheRunsOfAParagraphAndKeepsLineBreaks() throws IOException {
        assertThat(
                        text(
                                PptxFixtures.presentation(
                                        """
                                        <a:p>
                                          <a:r><a:t>Hel</a:t></a:r>
                                          <a:r><a:t>lo </a:t></a:r><a:fld><a:t>7</a:t></a:fld>
                                          <a:br/>
                                          <a:r><a:t>next</a:t></a:r>
                                        </a:p>
                                        """)))
                .containsExactly("Slide 1", "Hello 7", "next");
    }

    @Test
    void leavesOutParagraphsWithoutText() throws IOException {
        assertThat(
                        text(
                                PptxFixtures.presentation(
                                        "<a:p/>"
                                                + paragraph("One", " ", "")
                                                + "<a:p><a:br/><a:endParaRPr/></a:p>"
                                                + paragraph("Two"))))
                .containsExactly("Slide 1", "One", "Two");
    }

    @Test
    void readsTablesAndGroupedShapes() throws IOException {
        var cell = "<a:tc><a:txBody><a:p><a:r><a:t>%s</a:t></a:r></a:p></a:txBody></a:tc>";
        assertThat(
                        text(
                                PptxFixtures.presentation(
                                        "<p:graphicFrame><a:graphic><a:graphicData><a:tbl><a:tr>"
                                                + cell.formatted("Left")
                                                + cell.formatted("Right")
                                                + "</a:tr></a:tbl></a:graphicData></a:graphic>"
                                                + "</p:graphicFrame><p:grpSp><p:grpSp>"
                                                + paragraph("Grouped")
                                                + "</p:grpSp></p:grpSp>")))
                .containsExactly("Slide 1", "Left", "Right", "Grouped");
    }

    @Test
    void readsTextWithAFallbackOnce() throws IOException {
        assertThat(
                        text(
                                PptxFixtures.presentation(
                                        "<mc:AlternateContent><mc:Choice>"
                                                + paragraph("New")
                                                + "</mc:Choice><mc:Fallback>"
                                                + paragraph("New", "Old")
                                                + "</mc:Fallback></mc:AlternateContent>"
                                                + paragraph("After"))))
                .containsExactly("Slide 1", "New", "After");
    }

    @Test
    void ignoresTextOutsideParagraphsAndOfOtherVocabularies() throws IOException {
        assertThat(
                        text(
                                PptxFixtures.presentation(
                                        paragraph("One")
                                                + "<t>no namespace</t><p:t>other</p:t>"
                                                + "<a:t>stray</a:t>",
                                        paragraph("Two"))))
                .containsExactly("Slide 1", "One", "Slide 2", "Two");
    }

    @Test
    void numbersSlidesWithoutText() throws IOException {
        assertThat(text(PptxFixtures.presentation("<p:pic/>", paragraph("Text"), "")))
                .containsExactly("Slide 1", "Slide 2", "Text", "Slide 3");
    }

    @Test
    void aPresentationWithoutTextIsEmpty() throws IOException {
        assertFailure(PptxFixtures.presentation("<p:pic/>", paragraph(" ")), Reason.EMPTY_TEXT);
        assertFailure(PptxFixtures.presentation(), Reason.EMPTY_TEXT);
    }

    @Test
    void readsARepeatedSlideOnceAndKeepsThePositionsOfTheOthers() throws IOException {
        var entries =
                PptxFixtures.entries(
                        slide("a") + slide("a") + slide("again") + slide("b"),
                        relationship("a", "slides/slide1.xml")
                                + relationship("again", "./slides/../slides/slide1.xml")
                                + relationship("b", "slides/slide2.xml"));
        entries.put(FIRST, slideXml(paragraph("A")));
        entries.put("ppt/slides/slide2.xml", slideXml(paragraph("B")));
        assertThat(lines(entries)).containsExactly("Slide 1", "A", "Slide 4", "B");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "slides/slide1.xml",
                "/ppt/slides/slide1.xml",
                "./slides/slide1.xml",
                "../ppt/slides/slide1.xml"
            })
    void resolvesTargetsAgainstTheFolderOfThePresentation(String target) throws IOException {
        var entries = PptxFixtures.entries(slide("a"), relationship("a", target));
        entries.put(FIRST, slideXml(paragraph("Found")));
        assertThat(lines(entries)).containsExactly("Slide 1", "Found");
    }

    @Test
    void readsStrictOpenXmlPresentations() throws IOException {
        var entries = PptxFixtures.entries(slide("a"), relationship("a", "slides/slide1.xml"));
        entries.put(FIRST, slideXml(paragraph("Strict")));
        entries.replaceAll(
                (name, xml) ->
                        xml.replaceAll(
                                "http://schemas.openxmlformats.org/(\\w+)/2006/(main|relationships)\"",
                                "http://purl.oclc.org/ooxml/$1/$2\""));
        assertThat(entries.get(FIRST)).contains("http://purl.oclc.org/ooxml/drawingml/main");
        assertThat(lines(entries)).containsExactly("Slide 1", "Strict");
    }

    @Test
    void doesNotReadNotesCommentsMastersOrLayouts() throws IOException {
        var entries = PptxFixtures.entries(slide("a"), relationship("a", "slides/slide1.xml"));
        for (var name :
                List.of(
                        "notesSlides/notesSlide1.xml",
                        "comments/comment1.xml",
                        "slideMasters/slideMaster1.xml",
                        "slideLayouts/slideLayout1.xml"))
            // They do not count towards the size limit either.
            entries.put("ppt/" + name, slideXml(paragraph("Private" + " ".repeat(1024 * 1024))));
        entries.put(FIRST, slideXml(paragraph("Text")));
        assertThat(lines(entries)).containsExactly("Slide 1", "Text");
    }

    @Test
    void rejectsAPresentationWithAMissingSlideWithAFixedReason() throws IOException {
        for (var relationships :
                List.of(
                        "",
                        relationship("b", "slides/missing.xml"),
                        relationship("b", "slides/slide1.xml")
                                .replace("Target=", "TargetMode=\"External\" Target="),
                        relationship("b", "../../ppt/slides/slide1.xml"),
                        relationship("b", "./".repeat(1_000) + "slides/slide1.xml"),
                        "<Relationship Id=\"b\"/><Relationship Target=\"slides/slide1.xml\"/>")) {
            var entries =
                    PptxFixtures.entries(
                            slide("a") + slide("b"),
                            relationship("a", "slides/slide1.xml") + relationships);
            entries.put(FIRST, slideXml(paragraph("Private notes")));
            assertFailure(EpubFixtures.zip(entries), Reason.PPTX_UNREADABLE);
        }
    }

    @Test
    void rejectsCorruptFilesWithAFixedReason() throws IOException {
        assertFailure(new byte[] {1, 2, 3}, Reason.PPTX_UNREADABLE);
        var complete = PptxFixtures.entries(slide("a"), relationship("a", "slides/slide1.xml"));
        complete.put(FIRST, slideXml(paragraph("Private notes")));
        for (var name : List.copyOf(complete.keySet())) {
            var missing = new LinkedHashMap<>(complete);
            missing.remove(name);
            assertFailure(EpubFixtures.zip(missing), Reason.PPTX_UNREADABLE);
            var broken = new LinkedHashMap<>(complete);
            broken.computeIfPresent(name, (key, xml) -> xml.substring(0, xml.length() - 5));
            assertFailure(EpubFixtures.zip(broken), Reason.PPTX_UNREADABLE);
        }
        complete.computeIfPresent(
                PptxFixtures.PRESENTATION, (name, xml) -> xml.replace("r:id=\"a\"", ""));
        assertFailure(EpubFixtures.zip(complete), Reason.PPTX_UNREADABLE);
    }

    @Test
    void rejectsAFileCutOffAtAnyPointWithAFixedReason() throws IOException {
        var file = PptxFixtures.presentation(paragraph("Private notes"));
        // The archive directory follows the entries and is not needed to read them.
        var end = new String(file, StandardCharsets.ISO_8859_1).indexOf("PK\u0001\u0002") - 32;
        for (var length = 1; length < end; length++)
            assertFailure(Arrays.copyOf(file, length), Reason.PPTX_UNREADABLE);
    }

    @Test
    void refusesDeclaredEntities() throws IOException {
        var entries = PptxFixtures.entries(slide("a"), relationship("a", "slides/slide1.xml"));
        entries.put(
                FIRST,
                slideXml(paragraph("&x;"))
                        .replace("?><p:sld", "?><!DOCTYPE d [<!ENTITY x \"Text\">]><p:sld"));
        assertFailure(EpubFixtures.zip(entries), Reason.PPTX_UNREADABLE);
    }

    @Test
    void refusesMoreSlidesThanAnArchiveMayHaveEntries() throws IOException {
        var entries =
                PptxFixtures.entries(
                        slide("a").repeat(ZippedEntries.MAXIMUM_ENTRIES + 1),
                        relationship("a", "slides/slide1.xml"));
        entries.put(FIRST, slideXml(paragraph("Text")));
        assertFailure(EpubFixtures.zip(entries), Reason.PPTX_UNREADABLE);
    }

    @Test
    void boundsTheDecompressedSizeOfAllSlidesTogether() throws IOException {
        var half = " ".repeat(600 * 1024);
        assertThat(text(PptxFixtures.presentation(paragraph("One" + half))))
                .containsExactly("Slide 1", "One");
        var file = PptxFixtures.presentation(paragraph("One" + half), paragraph("Two" + half));
        assertThat(file.length).isLessThan(8 * 1024);
        assertFailure(file, Reason.INPUT_TOO_LARGE);
    }

    @Test
    void leavesTheCallerOwnedStreamOpen() throws IOException {
        var closed = new boolean[1];
        var input =
                new ByteArrayInputStream(PptxFixtures.presentation(paragraph("Text"))) {
                    @Override
                    public void close() {
                        closed[0] = true;
                    }
                };
        extractor.extract(input);
        assertThat(closed[0]).isFalse();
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
