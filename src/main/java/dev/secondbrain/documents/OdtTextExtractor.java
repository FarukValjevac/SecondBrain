package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.EOFException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.List;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the body text of an OpenDocument text file (.odt). Only paragraphs and headings of
 * content.xml are read; annotations, tracked changes, notes and images are ignored. {@link
 * ZippedXmlReader} bounds the input.
 */
final class OdtTextExtractor {
    /** Repeated spaces are stored as a number, so a small file could ask for any amount. */
    static final int MAXIMUM_REPEATED_SPACES = 1_000_000;

    private static final String OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    private static final String TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    private static final String DRAW = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
    private static final String SVG = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";
    private final ZippedXmlReader content;

    OdtTextExtractor(long maximumContentBytes) {
        content = new ZippedXmlReader("content.xml", maximumContentBytes, Reason.ODT_UNREADABLE);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> extract(InputStream input) {
        try {
            return content.lines(input, reader -> new Body().read(reader));
        } catch (TextExtractionException failure) {
            // The file ended inside an entry before content.xml: it is cut off, not unavailable.
            if (failure.getCause() instanceof EOFException)
                throw new TextExtractionException(Reason.ODT_UNREADABLE, failure);
            throw failure;
        }
    }

    /** The text of one document while its XML is read. */
    private static final class Body {
        private final StringBuilder text = new StringBuilder();
        // A text box inside a paragraph holds paragraphs of its own.
        private final ArrayDeque<Paragraph> open = new ArrayDeque<>();
        private int repeatedSpacesLeft = MAXIMUM_REPEATED_SPACES;
        private boolean inBody;
        // The current element is a frame, whose only readable child is a text box.
        private boolean inFrame;

        CharSequence read(XMLStreamReader reader) throws XMLStreamException {
            var skippedDepth = 0;
            var events = 0;
            while (reader.hasNext()) {
                if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
                switch (reader.next()) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (skippedDepth > 0 || isSkipped(reader)) skippedDepth++;
                        else start(reader);
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (skippedDepth > 0) skippedDepth--;
                        else end(reader);
                    }
                    case XMLStreamConstants.CHARACTERS -> {
                        if (skippedDepth == 0 && !open.isEmpty())
                            open.peek().append(reader.getText());
                    }
                    default -> {}
                }
            }
            return text;
        }

        private boolean isSkipped(XMLStreamReader reader) {
            var name = reader.getLocalName();
            var namespace = reader.getNamespaceURI();
            if (inFrame) return !(DRAW.equals(namespace) && name.equals("text-box"));
            return switch (namespace) {
                case OFFICE -> name.equals("annotation");
                case TEXT -> name.equals("tracked-changes") || name.equals("note");
                case SVG -> name.equals("title") || name.equals("desc");
                case null, default -> false;
            };
        }

        private void start(XMLStreamReader reader) {
            var name = reader.getLocalName();
            switch (reader.getNamespaceURI()) {
                case OFFICE -> {
                    if (name.equals("text")) inBody = true;
                }
                case DRAW -> inFrame = name.equals("frame");
                case TEXT -> {
                    if (!inBody) return;
                    if (isParagraph(name)) open.push(new Paragraph());
                    else if (!open.isEmpty()) startInline(name, reader);
                }
                case null, default -> {}
            }
        }

        private void startInline(String name, XMLStreamReader reader) {
            var paragraph = open.peek().text;
            switch (name) {
                case "tab" -> paragraph.append('\t');
                case "line-break" -> paragraph.append('\n');
                case "s" -> appendSpaces(paragraph, reader.getAttributeValue(TEXT, "c"));
                default -> {}
            }
        }

        private void end(XMLStreamReader reader) {
            var name = reader.getLocalName();
            switch (reader.getNamespaceURI()) {
                case OFFICE -> {
                    if (name.equals("text")) inBody = false;
                }
                // A text box ends inside its frame.
                case DRAW -> inFrame = name.equals("text-box");
                case TEXT -> {
                    if (inBody && isParagraph(name)) text.append(open.pop().text).append('\n');
                }
                case null, default -> {}
            }
        }

        private static boolean isParagraph(String name) {
            return name.equals("p") || name.equals("h");
        }

        private void appendSpaces(StringBuilder paragraph, String count) {
            // The first space always fits, so words stay separate once the limit is reached.
            var spaces = Math.clamp(parseCount(count), 0, 1 + repeatedSpacesLeft);
            repeatedSpacesLeft -= Math.max(0, spaces - 1);
            paragraph.repeat(' ', spaces);
        }

        private static int parseCount(String count) {
            if (count == null) return 1;
            try {
                return Integer.parseInt(count);
            } catch (NumberFormatException invalid) {
                return 1;
            }
        }
    }

    /** White space in the XML is only layout: any run of it counts as one space, or none first. */
    private static final class Paragraph {
        private final StringBuilder text = new StringBuilder();
        private boolean afterSpace = true;

        void append(String characters) {
            for (var index = 0; index < characters.length(); index++) {
                var character = characters.charAt(index);
                var space =
                        character == ' '
                                || character == '\t'
                                || character == '\n'
                                || character == '\r';
                if (!space) text.append(character);
                else if (!afterSpace) text.append(' ');
                afterSpace = space;
            }
        }
    }
}
