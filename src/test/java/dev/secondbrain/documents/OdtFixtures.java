package dev.secondbrain.documents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds minimal OpenDocument text files (.odt) around made-up content. */
final class OdtFixtures {
    private static final String OPEN_DOCUMENT = "urn:oasis:names:tc:opendocument:xmlns:";

    private OdtFixtures() {}

    /** Wraps raw content of office:text in a complete package. */
    static byte[] document(String textXml) throws IOException {
        return zip(contentXml("<office:body><office:text>" + textXml + "</office:text>"));
    }

    /** Everything up to the end of office:body, so callers choose what surrounds the text. */
    static String contentXml(String bodyXml) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content"
                + namespace("office", "office:1.0")
                + namespace("text", "text:1.0")
                + namespace("table", "table:1.0")
                + namespace("draw", "drawing:1.0")
                + namespace("svg", "svg-compatible:1.0")
                + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + bodyXml
                + "</office:body></office:document-content>";
    }

    static byte[] zip(String contentXml) throws IOException {
        return zip("content.xml", contentXml.getBytes(StandardCharsets.UTF_8), ZipEntry.DEFLATED);
    }

    static byte[] zip(String name, byte[] content, int method) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            entry(
                    zip,
                    "mimetype",
                    "application/vnd.oasis.opendocument.text".getBytes(StandardCharsets.UTF_8),
                    ZipEntry.STORED);
            entry(
                    zip,
                    "styles.xml",
                    contentXml("<office:body><text:p>Page header</text:p>")
                            .getBytes(StandardCharsets.UTF_8),
                    ZipEntry.DEFLATED);
            entry(zip, name, content, method);
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content, int method)
            throws IOException {
        var entry = new ZipEntry(name);
        entry.setMethod(method);
        if (method == ZipEntry.STORED) {
            var checksum = new CRC32();
            checksum.update(content);
            entry.setSize(content.length);
            entry.setCrc(checksum.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private static String namespace(String prefix, String name) {
        return " xmlns:" + prefix + "=\"" + OPEN_DOCUMENT + name + "\"";
    }
}
