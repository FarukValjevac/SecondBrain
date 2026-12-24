package dev.secondbrain.documents;

import java.util.HashMap;
import java.util.Map;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads a relationships file (.rels) of an Office document. The main file names its parts by
 * identifier only; this file says where each part is.
 */
final class OfficeRelationships {
    private OfficeRelationships() {}

    /**
     * The archive paths by identifier. Targets are relative to the folder of the main file. A
     * target outside the archive, such as a web link, is left out.
     */
    static Map<String, String> paths(XMLStreamReader reader, String folder)
            throws XMLStreamException {
        var paths = new HashMap<String, String>();
        var events = 0;
        while (reader.hasNext()) {
            if ((++events & 0xFFF) == 0) TextLines.checkInterruption();
            if (reader.next() != XMLStreamConstants.START_ELEMENT
                    || !reader.getLocalName().equals("Relationship")) continue;
            var identifier = reader.getAttributeValue(null, "Id");
            var target = reader.getAttributeValue(null, "Target");
            if (identifier == null
                    || target == null
                    || "External".equals(reader.getAttributeValue(null, "TargetMode"))) continue;
            ArchivePaths.resolve(folder, target)
                    .ifPresent(path -> paths.putIfAbsent(identifier, path));
        }
        return paths;
    }
}
