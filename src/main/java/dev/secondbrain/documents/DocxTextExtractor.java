package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.InputStream;
import java.util.List;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the body text of a Word .docx file. Only word/document.xml is parsed; headers, footers,
 * comments, deleted revisions and images are ignored. {@link ZippedXmlReader} bounds the input.
 */
final class DocxTextExtractor {
    private static final String WORD =
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final ZippedXmlReader document;

    DocxTextExtractor(long maximumBodyBytes) {
        document =
                new ZippedXmlReader("word/document.xml", maximumBodyBytes, Reason.DOCX_UNREADABLE);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> extract(InputStream input) {
        // Encrypted and legacy Word files are not zip archives, so they fail as unreadable.
        return document.lines(input, DocxTextExtractor::body);
    }

    private static CharSequence body(XMLStreamReader reader) throws XMLStreamException {
        var text = new StringBuilder();
        var inText = false;
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            var event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT
                    && WORD.equals(reader.getNamespaceURI())) {
                switch (reader.getLocalName()) {
                    case "t" -> inText = true;
                    case "tab" -> text.append('\t');
                    case "br", "cr" -> text.append('\n');
                    default -> {}
                }
            } else if (event == XMLStreamConstants.END_ELEMENT
                    && WORD.equals(reader.getNamespaceURI())) {
                switch (reader.getLocalName()) {
                    case "t" -> inText = false;
                    case "p" -> text.append('\n');
                    default -> {}
                }
            } else if (inText && event == XMLStreamConstants.CHARACTERS) {
                text.append(reader.getText());
            }
        }
        return text;
    }
}
