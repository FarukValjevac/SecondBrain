package dev.secondbrain.documents;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds minimal PowerPoint presentations (.pptx) around made-up slides. */
final class PptxFixtures {
    static final String PRESENTATION = "ppt/presentation.xml";
    static final String RELATIONSHIPS = "ppt/_rels/presentation.xml.rels";
    private static final String FORMATS = "http://schemas.openxmlformats.org/";

    private PptxFixtures() {}

    /**
     * A complete presentation. The slides are stored before the files that list them, last slide
     * first, and are numbered in that order.
     */
    static byte[] presentation(String... shapes) throws IOException {
        var entries = new LinkedHashMap<String, String>();
        var slides = new StringBuilder();
        var relationships = new StringBuilder();
        for (var index = shapes.length - 1; index >= 0; index--) {
            var file = "slides/slide" + (shapes.length - index) + ".xml";
            entries.put("ppt/" + file, slideXml(shapes[index]));
            relationships.append(relationship("rId" + index, file));
        }
        for (var index = 0; index < shapes.length; index++) slides.append(slide("rId" + index));
        entries.putAll(entries(slides.toString(), relationships.toString()));
        return EpubFixtures.zip(entries);
    }

    /** The entries of a presentation without its slides, for tests that add their own. */
    static Map<String, String> entries(String slides, String relationships) {
        var entries = new LinkedHashMap<String, String>();
        entries.put(PRESENTATION, presentationXml(slides));
        entries.put(RELATIONSHIPS, relationshipsXml(relationships));
        return entries;
    }

    private static String presentationXml(String slides) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><p:presentation"
                + namespaces()
                + "><p:sldMasterIdLst><p:sldMasterId id=\"1\" r:id=\"master\"/></p:sldMasterIdLst>"
                + "<p:sldIdLst>"
                + slides
                + "</p:sldIdLst><p:extLst><p:ext><p14:sectionLst"
                + " xmlns:p14=\"http://schemas.microsoft.com/office/powerpoint/2010/main\">"
                + "<p14:section><p14:sldIdLst><p14:sldId id=\"256\"/></p14:sldIdLst></p14:section>"
                + "</p14:sectionLst></p:ext></p:extLst></p:presentation>";
    }

    private static String relationshipsXml(String relationships) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\""
                + FORMATS
                + "package/2006/relationships\">"
                + relationship("master", "slideMasters/slideMaster1.xml")
                + relationships
                + "</Relationships>";
    }

    static String slide(String relationship) {
        return "<p:sldId id=\"256\" r:id=\"" + relationship + "\"/>";
    }

    static String relationship(String id, String target) {
        return "<Relationship Id=\"%s\" Type=\"%sofficeDocument/2006/relationships/slide\" Target=\"%s\"/>"
                .formatted(id, FORMATS, target);
    }

    static String slideXml(String shapes) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><p:sld"
                + namespaces()
                + " xmlns:mc=\""
                + FORMATS
                + "markup-compatibility/2006\"><p:cSld><p:spTree>"
                + shapes
                + "</p:spTree></p:cSld></p:sld>";
    }

    /** A text box with one paragraph per text. */
    static String paragraph(String... texts) {
        var paragraphs = new StringBuilder("<p:sp><p:txBody><a:bodyPr/>");
        for (var text : texts)
            paragraphs.append("<a:p><a:r><a:rPr/><a:t>").append(text).append("</a:t></a:r></a:p>");
        return paragraphs.append("</p:txBody></p:sp>").toString();
    }

    private static String namespaces() {
        return " xmlns:a=\"%1$sdrawingml/2006/main\" xmlns:p=\"%1$spresentationml/2006/main\" xmlns:r=\"%1$sofficeDocument/2006/relationships\""
                .formatted(FORMATS);
    }
}
