package dev.secondbrain.documents;

import java.util.ArrayDeque;
import java.util.Optional;

/** Finds the entries of a zipped document that its own files link to. */
final class ArchivePaths {
    /**
     * Far longer than real documents need. The folder is part of the path of every link, so a long
     * one would multiply the work and memory by the number of links.
     */
    static final int MAXIMUM_LENGTH = 1_024;

    private ArchivePaths() {}

    /**
     * The path of a link in a file of the given folder, which is empty or ends with a slash. Empty
     * for a link that is too long or leaves the archive.
     */
    static Optional<String> resolve(String folder, String link) {
        if (folder.length() + link.length() > MAXIMUM_LENGTH) return Optional.empty();
        var path = new ArrayDeque<String>();
        for (var segment : (link.startsWith("/") ? link : folder + link).split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (!segment.equals("..")) path.addLast(segment);
            else if (path.pollLast() == null) return Optional.empty();
        }
        return Optional.of(String.join("/", path));
    }
}
