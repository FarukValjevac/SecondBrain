package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.zip.ZipException;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the XML of zipped documents with the JDK's zip and XML readers. {@link ZippedEntries}
 * bounds the input against zip bombs, and DTDs and external entities are disabled against XML
 * entity attacks. A file that is not such a document, or is cut off, fails as unreadable.
 */
final class ZippedXmlReader {
    private final long maximumContentBytes;
    private final Reason unreadable;
    private final XMLInputFactory xml;

    interface XmlParser<T> {
        T parse(XMLStreamReader reader) throws XMLStreamException;
    }

    private interface Read<T> {
        T run() throws IOException, XMLStreamException;
    }

    /** The maximum covers everything that is read from one document, decompressed. */
    ZippedXmlReader(long maximumContentBytes, Reason unreadable) {
        this.unreadable = Objects.requireNonNull(unreadable, "unreadable");
        if (maximumContentBytes < 1)
            throw new IllegalArgumentException("Maximum document content size must be positive");
        this.maximumContentBytes = maximumContentBytes;
        xml = XMLInputFactory.newDefaultFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xml.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        xml.setProperty(XMLInputFactory.IS_COALESCING, true);
        // The JDK counts escaped characters such as &amp; as entities and allows 100,000 per file,
        // too few for a large spreadsheet. Without DTDs there are no others, and none is longer
        // than its escape, so the size of the content is limit enough.
        var maximumEscapes = (int) Math.min(Integer.MAX_VALUE, maximumContentBytes);
        xml.setProperty("jdk.xml.maxGeneralEntitySizeLimit", maximumEscapes);
        xml.setProperty("jdk.xml.totalEntitySizeLimit", maximumEscapes);
    }

    /**
     * Reads a document whose text is in one entry; the parser returns it with one line per
     * paragraph. The caller owns the input stream; it is not closed here.
     */
    List<ExtractedText.Line> lines(
            InputStream input, String entryName, XmlParser<CharSequence> parser) {
        Objects.requireNonNull(input, "input");
        return read(
                () -> {
                    var entries = new ZippedEntries(input, maximumContentBytes);
                    for (var name = entries.next(); name != null; name = entries.next())
                        if (name.equals(entryName))
                            return TextLines.split(parse(entries.content(), parser));
                    throw new TextExtractionException(unreadable);
                });
    }

    /**
     * Collects the wanted entries by name, for documents that spread their text over several
     * entries in any order. The caller owns the input stream; it is not closed here.
     */
    Map<String, byte[]> entries(InputStream input, Predicate<String> wanted) {
        Objects.requireNonNull(input, "input");
        return read(
                () -> {
                    var entries = new ZippedEntries(input, maximumContentBytes);
                    var contents = new HashMap<String, byte[]>();
                    for (var name = entries.next(); name != null; name = entries.next())
                        if (wanted.test(name) && !contents.containsKey(name))
                            contents.put(name, entries.content().readAllBytes());
                    return contents;
                });
    }

    /** The content of a collected entry that the document cannot do without. */
    byte[] entry(Map<String, byte[]> entries, String name) {
        var content = entries.get(name);
        if (content == null) throw new TextExtractionException(unreadable);
        return content;
    }

    /** Parses the content of one collected entry. */
    <T> T parse(byte[] content, XmlParser<T> parser) {
        return read(() -> parse(new ByteArrayInputStream(content), parser));
    }

    /** Whether the reader is at an element of this name in one of the namespaces. */
    static boolean isElement(XMLStreamReader reader, Set<String> namespaces, String name) {
        var namespace = reader.getNamespaceURI();
        return reader.getLocalName().equals(name)
                && namespace != null
                && namespaces.contains(namespace);
    }

    private <T> T parse(InputStream content, XmlParser<T> parser) throws XMLStreamException {
        var reader = xml.createXMLStreamReader(content);
        try {
            return parser.parse(reader);
        } finally {
            reader.close();
        }
    }

    private <T> T read(Read<T> read) {
        try {
            return read.run();
        } catch (ZipException | EOFException | XMLStreamException corrupt) {
            // The XML reader may wrap a budget failure raised while it was reading input.
            for (Throwable cause = corrupt.getCause(); cause != null; cause = cause.getCause())
                if (cause instanceof TextExtractionException limit) throw limit;
            throw new TextExtractionException(unreadable, corrupt);
        } catch (IOException unavailable) {
            throw new TextExtractionException(Reason.SOURCE_UNAVAILABLE, unavailable);
        }
    }
}
