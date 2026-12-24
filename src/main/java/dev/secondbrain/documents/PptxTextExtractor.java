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
 * Reads the slides of a PowerPoint presentation (.pptx) in the order of the presentation, each
 * after a line with its number. Speaker notes, comments, masters and layouts are ignored. {@link
 * ZippedXmlReader} bounds the input.
 */
final class PptxTextExtractor {
    private static final String FOLDER = "ppt/";
    private static final String PRESENTATION = FOLDER + "presentation.xml";
    private static final String RELATIONSHIPS = FOLDER + "_rels/presentation.xml.rels";
    private static final String SLIDES = FOLDER + "slides/";

    // PowerPoint writes the second namespace of each pair when it saves as "Strict Open XML".
    private static final Set<String> PRESENTATION_XML =
            Set.of(
                    "http://schemas.openxmlformats.org/presentationml/2006/main",
                    "http://purl.oclc.org/ooxml/presentationml/main");
    private static final Set<String> RELATIONSHIP_REFERENCE =
            Set.of(
                    "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
                    "http://purl.oclc.org/ooxml/officeDocument/relationships");
    private static final Set<String> DRAWING =
            Set.of(
                    "http://schemas.openxmlformats.org/drawingml/2006/main",
                    "http://purl.oclc.org/ooxml/drawingml/main");
    private static final String COMPATIBILITY =
            "http://schemas.openxmlformats.org/markup-compatibility/2006";

    private final ZippedXmlReader presentation;

    PptxTextExtractor(long maximumContentBytes) {
        presentation = new ZippedXmlReader(maximumContentBytes, Reason.PPTX_UNREADABLE);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> extract(InputStream input) {
        // Password-protected presentations are not zip archives, so they fail as unreadable.
        var entries = presentation.entries(input, PptxTextExtractor::isNeeded);
        var slides =
                presentation.parse(
                        presentation.entry(entries, PRESENTATION), PptxTextExtractor::slides);
        var paths =
                presentation.parse(
                        presentation.entry(entries, RELATIONSHIPS),
                        reader -> OfficeRelationships.paths(reader, FOLDER));
        var text = new StringBuilder();
        var containsText = false;
        // References that repeat cannot multiply the text of a small file.
        var visited = new HashSet<String>();
        for (var index = 0; index < slides.size(); index++) {
            TextLines.checkInterruption();
            var path = paths.get(slides.get(index));
            var slide = presentation.entry(entries, path);
            if (!visited.add(path)) continue;
            text.append("Slide ").append(index + 1).append('\n');
            containsText |= presentation.parse(slide, reader -> appendParagraphs(reader, text));
        }
        if (!containsText) throw new TextExtractionException(Reason.EMPTY_TEXT);
        return TextLines.split(text);
    }

    private static boolean isNeeded(String name) {
        return name.equals(PRESENTATION)
                || name.equals(RELATIONSHIPS)
                || (name.startsWith(SLIDES) && name.endsWith(".xml"));
    }

    /** The relationship identifiers of the slides, in the order of the presentation. */
    private static List<String> slides(XMLStreamReader reader) throws XMLStreamException {
        var slides = new ArrayList<String>();
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            // The sections of a presentation list its slides again, in a namespace of their own.
            if (reader.next() != XMLStreamConstants.START_ELEMENT
                    || !isElement(reader, PRESENTATION_XML, "sldId")) continue;
            // More slides than an archive may have entries cannot all exist.
            if (slides.size() == ZippedEntries.MAXIMUM_ENTRIES)
                throw new TextExtractionException(Reason.PPTX_UNREADABLE);
            slides.add(relationshipIdentifier(reader));
        }
        return slides;
    }

    /** Null when the slide has none; it cannot be found then. */
    private static String relationshipIdentifier(XMLStreamReader slide) {
        // The plain "id" beside it is another number.
        for (var namespace : RELATIONSHIP_REFERENCE) {
            var identifier = slide.getAttributeValue(namespace, "id");
            if (identifier != null) return identifier;
        }
        return null;
    }

    /** Appends one line per paragraph with text and tells whether there was any. */
    private static boolean appendParagraphs(XMLStreamReader reader, StringBuilder text)
            throws XMLStreamException {
        var slideStart = text.length();
        var paragraphStart = slideStart;
        var inText = false;
        var skippedDepth = 0;
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            var event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                if (skippedDepth > 0 || isFallback(reader)) skippedDepth++;
                else if (isElement(reader, DRAWING, "t")) inText = true;
                else if (isElement(reader, DRAWING, "br")) text.append('\n');
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (skippedDepth > 0) skippedDepth--;
                else if (isElement(reader, DRAWING, "t")) inText = false;
                else if (isElement(reader, DRAWING, "p")) {
                    if (isBlank(text, paragraphStart)) text.setLength(paragraphStart);
                    else text.append('\n');
                    paragraphStart = text.length();
                }
            } else if (event == XMLStreamConstants.CHARACTERS && inText && skippedDepth == 0) {
                text.append(reader.getText());
            }
        }
        // Only paragraphs count; this keeps stray text off the line of the next slide.
        text.setLength(paragraphStart);
        return paragraphStart > slideStart;
    }

    /** Repeats the text of its mc:Choice for programs that cannot show that one. */
    private static boolean isFallback(XMLStreamReader reader) {
        return reader.getLocalName().equals("Fallback")
                && COMPATIBILITY.equals(reader.getNamespaceURI());
    }

    private static boolean isElement(XMLStreamReader reader, Set<String> namespaces, String name) {
        var namespace = reader.getNamespaceURI();
        return reader.getLocalName().equals(name)
                && namespace != null
                && namespaces.contains(namespace);
    }

    private static boolean isBlank(CharSequence text, int start) {
        for (var index = start; index < text.length(); index++)
            if (!Character.isWhitespace(text.charAt(index))) return false;
        return true;
    }
}
