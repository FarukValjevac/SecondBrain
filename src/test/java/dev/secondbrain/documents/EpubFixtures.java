package dev.secondbrain.documents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds minimal EPUB books (.epub) around made-up chapters. */
final class EpubFixtures {
    static final String CONTAINER = "META-INF/container.xml";
    static final String PACKAGE = "OEBPS/content.opf";

    private EpubFixtures() {}

    /** A complete book; its chapters are stored before the package file and in reverse order. */
    static byte[] book(String... bodies) throws IOException {
        var manifest = new StringBuilder();
        var spine = new StringBuilder();
        var entries = new LinkedHashMap<String, String>();
        for (var index = bodies.length - 1; index >= 0; index--)
            entries.put("OEBPS/chapter" + index + ".xhtml", chapter(bodies[index]));
        for (var index = 0; index < bodies.length; index++) {
            manifest.append(item("c" + index, "chapter" + index + ".xhtml"));
            spine.append(reference("c" + index));
        }
        entries.put(PACKAGE, packageXml(manifest.toString(), spine.toString()));
        entries.put(CONTAINER, containerXml(PACKAGE));
        return zip(entries);
    }

    /** The entries of a book without its chapters, for tests that add their own. */
    static Map<String, String> entries(String manifest, String spine) {
        var entries = new LinkedHashMap<String, String>();
        entries.put(CONTAINER, containerXml(PACKAGE));
        entries.put(PACKAGE, packageXml(manifest, spine));
        return entries;
    }

    static String containerXml(String packagePath) {
        return "<?xml version=\"1.0\"?><container version=\"1.0\""
                + " xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles>"
                + "<rootfile full-path=\""
                + packagePath
                + "\" media-type=\"application/oebps-package+xml\"/>"
                + "<rootfile full-path=\"other.opf\" media-type=\"application/oebps-package+xml\"/>"
                + "</rootfiles></container>";
    }

    static String packageXml(String manifest, String spine) {
        return "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\""
                + " version=\"3.0\"><metadata/><manifest>"
                + manifest
                + "</manifest><spine>"
                + spine
                + "</spine></package>";
    }

    static String item(String id, String href) {
        return item(id, href, "application/xhtml+xml");
    }

    static String item(String id, String href, String mediaType) {
        return "<item id=\"%s\" href=\"%s\" media-type=\"%s\"/>".formatted(id, href, mediaType);
    }

    static String reference(String id) {
        return "<itemref idref=\"" + id + "\"/>";
    }

    static String chapter(String body) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!DOCTYPE html>"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head/><body>"
                + body
                + "</body></html>";
    }

    static byte[] zip(Map<String, String> entries) throws IOException {
        var bytes = new LinkedHashMap<String, byte[]>();
        entries.forEach((name, text) -> bytes.put(name, text.getBytes(StandardCharsets.UTF_8)));
        return zipBytes(bytes);
    }

    static byte[] zipBytes(Map<String, byte[]> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
