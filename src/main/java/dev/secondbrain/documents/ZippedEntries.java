package dev.secondbrain.documents;

import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * Walks the entries of a zip archive in the order they are stored. The number of entries, the
 * decompressed size of the entries that are read and that of the entries that are passed over are
 * each bounded for the whole archive, so a zip bomb stops early wherever it hides.
 */
final class ZippedEntries {
    static final int MAXIMUM_ENTRIES = 10_000;

    /** Large enough for the pictures of ordinary documents; passing over them costs only time. */
    static final long MAXIMUM_PASSED_OVER_BYTES = 1024L * 1024 * 1024;

    private final ZipInputStream zip;
    private final InputStream content;
    private final InputStream passedOver;
    private final byte[] buffer = new byte[8192];
    private int count;

    /** The caller owns the input stream; it is never closed here. */
    ZippedEntries(InputStream input, long maximumContentBytes) {
        zip = new ZipInputStream(input);
        content = new LimitedInput(zip, maximumContentBytes);
        passedOver = new LimitedInput(zip, MAXIMUM_PASSED_OVER_BYTES);
    }

    /** The name of the next entry, or null after the last one or when this is no zip archive. */
    String next() throws IOException {
        // The zip reader would pass over the rest of the entry without any limit.
        do TextLines.checkInterruption();
        while (passedOver.read(buffer) >= 0);
        var entry = zip.getNextEntry();
        if (entry == null) return null;
        if (++count > MAXIMUM_ENTRIES) throw new ZipException("Too many entries");
        return entry.getName();
    }

    /** The content of the current entry; what is read of all entries shares one budget. */
    InputStream content() {
        return content;
    }
}
