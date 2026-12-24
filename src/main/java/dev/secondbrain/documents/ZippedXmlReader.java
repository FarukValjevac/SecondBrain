package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads one XML entry of a zipped document with the JDK's zip and XML readers. Entry count and
 * decompressed size are bounded against zip bombs, and DTDs and external entities are disabled
 * against XML entity attacks.
 */
final class ZippedXmlReader {
    static final int MAXIMUM_ENTRIES = 10_000;
    private final String entryName;
    private final long maximumEntryBytes;
    private final Reason unreadable;
    private final XMLInputFactory xml;

    /** Turns the entry's XML into text with one line per paragraph. */
    interface TextParser {
        CharSequence parse(XMLStreamReader reader) throws XMLStreamException;
    }

    /** A file that is not such a document, or has no such entry, fails as unreadable. */
    ZippedXmlReader(String entryName, long maximumEntryBytes, Reason unreadable) {
        this.entryName = Objects.requireNonNull(entryName, "entryName");
        this.unreadable = Objects.requireNonNull(unreadable, "unreadable");
        if (maximumEntryBytes < 1)
            throw new IllegalArgumentException("Maximum document body size must be positive");
        this.maximumEntryBytes = maximumEntryBytes;
        xml = XMLInputFactory.newFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xml.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        xml.setProperty(XMLInputFactory.IS_COALESCING, true);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> lines(InputStream input, TextParser parser) {
        Objects.requireNonNull(input, "input");
        // Not closed: closing the zip reader would also close the caller-owned stream.
        var zip = new ZipInputStream(input);
        try {
            for (var count = 1; count <= MAXIMUM_ENTRIES; count++) {
                TextLines.checkInterruption();
                var entry = zip.getNextEntry();
                // Files that are not zip archives contain no entries.
                if (entry == null) break;
                if (entryName.equals(entry.getName()))
                    return TextLines.split(parse(new LimitedInput(zip, maximumEntryBytes), parser));
            }
        } catch (ZipException | XMLStreamException corrupt) {
            // The XML reader may wrap a budget failure raised while it was reading input.
            for (Throwable cause = corrupt.getCause(); cause != null; cause = cause.getCause())
                if (cause instanceof TextExtractionException limit) throw limit;
            throw new TextExtractionException(unreadable, corrupt);
        } catch (IOException unavailable) {
            throw new TextExtractionException(Reason.SOURCE_UNAVAILABLE, unavailable);
        }
        throw new TextExtractionException(unreadable);
    }

    private CharSequence parse(InputStream entry, TextParser parser) throws XMLStreamException {
        var reader = xml.createXMLStreamReader(entry);
        try {
            return parser.parse(reader);
        } finally {
            reader.close();
        }
    }
}
