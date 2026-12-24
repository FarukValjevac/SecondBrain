package dev.secondbrain.documents;

import dev.secondbrain.documents.TextExtractionException.Reason;

import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the chapters of an EPUB book in reading order. The container names the package file, whose
 * spine lists the chapters; {@link HtmlTextExtractor} reads each of them once. {@link
 * ZippedXmlReader} bounds the input.
 */
final class EpubTextExtractor {
    private static final String CONTAINER = "META-INF/container.xml";
    private static final String ENCRYPTION = "META-INF/encryption.xml";
    private static final Set<String> CHAPTER_TYPES =
            Set.of("application/xhtml+xml", "text/html", "text/x-oeb1-document");

    /**
     * Far longer than real books need. The package file's folder is part of the path of every
     * chapter, so a long one would multiply the work and memory by the number of chapters.
     */
    static final int MAXIMUM_PATH_LENGTH = 1_024;

    /**
     * Files that never hold a chapter. Which entries do is only known once the package file has
     * been read, and that may come last, so everything else is kept.
     */
    private static final Set<String> MEDIA_EXTENSIONS =
            Set.of(
                    "bmp", "css", "gif", "jpeg", "jpg", "js", "m4a", "mp3", "mp4", "ogg", "otf",
                    "png", "svg", "tif", "tiff", "ttf", "wav", "webm", "webp", "woff", "woff2");

    private final ZippedXmlReader book;

    EpubTextExtractor(long maximumContentBytes) {
        book = new ZippedXmlReader(maximumContentBytes, Reason.EPUB_UNREADABLE);
    }

    /** The caller owns the input stream; it is not closed here. */
    List<ExtractedText.Line> extract(InputStream input) {
        var entries = book.entries(input, EpubTextExtractor::mayBeNeeded);
        if (entries.containsKey(ENCRYPTION))
            throw new TextExtractionException(Reason.EPUB_ENCRYPTED);
        var packagePath = book.parse(entry(entries, CONTAINER), EpubTextExtractor::packagePath);
        var contents = book.parse(entry(entries, packagePath), EpubTextExtractor::contents);
        var text = new StringBuilder();
        for (var chapter : chapterPaths(packagePath, contents)) {
            TextLines.checkInterruption();
            text.append(HtmlTextExtractor.visibleXhtmlText(decode(entry(entries, chapter))));
            // Ends the last line and leaves a blank one before the next chapter.
            text.append("\n\n");
        }
        return TextLines.split(text);
    }

    private static boolean mayBeNeeded(String name) {
        var extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return !MEDIA_EXTENSIONS.contains(extension);
    }

    private static byte[] entry(Map<String, byte[]> entries, String path) {
        var content = entries.get(path);
        if (content == null) throw new TextExtractionException(Reason.EPUB_UNREADABLE);
        return content;
    }

    /** The path of the first package file; a book rarely has another rendition. */
    private static String packagePath(XMLStreamReader reader) throws XMLStreamException {
        while (reader.hasNext())
            if (reader.next() == XMLStreamConstants.START_ELEMENT
                    && reader.getLocalName().equals("rootfile"))
                return reader.getAttributeValue(null, "full-path");
        return null;
    }

    private record Item(String href, String mediaType) {}

    /** The files of a book by identifier, and the identifiers in reading order. */
    private record Contents(Map<String, Item> manifest, Set<String> spine) {}

    private static Contents contents(XMLStreamReader reader) throws XMLStreamException {
        var contents = new Contents(new HashMap<>(), new LinkedHashSet<>());
        var depth = 0;
        var events = 0;
        // Collections inside the package have manifests of their own, at a deeper level.
        var section = "";
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            var event = reader.next();
            if (event == XMLStreamConstants.END_ELEMENT) depth--;
            if (event != XMLStreamConstants.START_ELEMENT) continue;
            depth++;
            var name = reader.getLocalName();
            if (depth == 2) section = name;
            if (depth != 3) continue;
            if (section.equals("manifest") && name.equals("item"))
                contents.manifest.putIfAbsent(
                        reader.getAttributeValue(null, "id"),
                        new Item(
                                reader.getAttributeValue(null, "href"),
                                reader.getAttributeValue(null, "media-type")));
            else if (section.equals("spine") && name.equals("itemref"))
                contents.spine.add(reader.getAttributeValue(null, "idref"));
        }
        return contents;
    }

    /** Every chapter once, so references that repeat cannot multiply the text of a small file. */
    private static Set<String> chapterPaths(String packagePath, Contents contents) {
        // More chapters than an archive may have entries cannot all exist.
        if (contents.spine.isEmpty() || contents.spine.size() > ZippedEntries.MAXIMUM_ENTRIES)
            throw new TextExtractionException(Reason.EPUB_UNREADABLE);
        var folder = packagePath.substring(0, packagePath.lastIndexOf('/') + 1);
        var paths = new LinkedHashSet<String>();
        for (var identifier : contents.spine) {
            TextLines.checkInterruption();
            var item = contents.manifest.get(identifier);
            if (item == null || item.href == null || item.mediaType == null)
                throw new TextExtractionException(Reason.EPUB_UNREADABLE);
            if (CHAPTER_TYPES.contains(item.mediaType.strip().toLowerCase(Locale.ROOT)))
                paths.add(resolve(folder, item.href));
        }
        return paths;
    }

    /** The archive path of a link in the package file, which is relative to that file's folder. */
    private static String resolve(String folder, String href) {
        var link = percentDecoded(href.split("[#?]", 2)[0]);
        if (folder.length() + link.length() > MAXIMUM_PATH_LENGTH)
            throw new TextExtractionException(Reason.EPUB_UNREADABLE);
        var path = new ArrayDeque<String>();
        for (var segment : (link.startsWith("/") ? link : folder + link).split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (!segment.equals("..")) path.addLast(segment);
            else if (path.pollLast() == null)
                // The link leaves the archive.
                throw new TextExtractionException(Reason.EPUB_UNREADABLE);
        }
        return String.join("/", path);
    }

    private static String percentDecoded(String link) {
        try {
            // Unlike in a form, a plus sign in a path is no space.
            return URLDecoder.decode(link.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            // A file name with a bare percent sign.
            return link;
        }
    }

    private static CharSequence decode(byte[] chapter) {
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(chapter));
            var marked = !text.isEmpty() && text.charAt(0) == '\uFEFF';
            return marked ? text.subSequence(1, text.length()) : text;
        } catch (CharacterCodingException invalidEncoding) {
            throw new TextExtractionException(Reason.INVALID_ENCODING, invalidEncoding);
        }
    }
}
