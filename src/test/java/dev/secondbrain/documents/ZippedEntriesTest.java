package dev.secondbrain.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.secondbrain.documents.TextExtractionException.Reason;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

class ZippedEntriesTest {
    private static final int MEGABYTE = 1024 * 1024;

    @Test
    void sharesOneBudgetBetweenAllEntriesThatAreRead() throws IOException {
        var entries = new ZippedEntries(new ByteArrayInputStream(archive(3, 100)), 250);
        entries.next();
        assertThat(entries.content().readAllBytes()).hasSize(100);
        entries.next();
        assertThat(entries.content().readAllBytes()).hasSize(100);
        entries.next();
        assertFailure(() -> entries.content().readAllBytes(), Reason.INPUT_TOO_LARGE);
    }

    @Test
    void passesOverEntriesOutsideTheContentBudget() throws IOException {
        var entries = new ZippedEntries(new ByteArrayInputStream(archive(2, MEGABYTE)), 1);
        assertThat(entries.next()).isEqualTo("0");
        assertThat(entries.next()).isEqualTo("1");
        assertThat(entries.next()).isNull();
    }

    @Test
    void boundsWhatAllPassedOverEntriesDecompressTo() throws IOException {
        // Two entries that each fit, but not together.
        var archive = archive(2, 600 * MEGABYTE);
        assertThat(archive.length).isLessThan(10 * MEGABYTE);
        var entries = new ZippedEntries(new ByteArrayInputStream(archive), 1);
        assertThat(entries.next()).isEqualTo("0");
        assertThat(entries.next()).isEqualTo("1");
        assertFailure(entries::next, Reason.INPUT_TOO_LARGE);
    }

    @Test
    void stopsInsideAPassedOverEntryWhenInterrupted() throws IOException {
        var archive = archive(1, 100 * MEGABYTE);
        var input =
                new ByteArrayInputStream(archive) {
                    @Override
                    public synchronized int read(byte[] bytes, int offset, int length) {
                        if (pos > archive.length / 2) Thread.currentThread().interrupt();
                        return super.read(bytes, offset, length);
                    }
                };
        var entries = new ZippedEntries(input, 1);
        entries.next();
        try {
            assertFailure(entries::next, Reason.CANCELLED);
        } finally {
            Thread.interrupted();
        }
        assertThat(input.available()).isGreaterThan(archive.length / 4);
    }

    @Test
    void acceptsTheMaximumNumberOfEntriesAndRejectsMore() throws IOException {
        var maximum = ZippedEntries.MAXIMUM_ENTRIES;
        assertThat(count(archive(maximum, 0))).isEqualTo(maximum);
        var tooMany = archive(maximum + 1, 0);
        assertThatThrownBy(() -> count(tooMany)).isInstanceOf(ZipException.class);
    }

    private static int count(byte[] archive) throws IOException {
        var entries = new ZippedEntries(new ByteArrayInputStream(archive), 1);
        var count = 0;
        while (entries.next() != null) count++;
        return count;
    }

    /** Entries named by their position, filled with zeros. */
    private static byte[] archive(int entries, int size) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var block = new byte[MEGABYTE];
        try (var zip = new ZipOutputStream(bytes)) {
            zip.setLevel(Deflater.BEST_SPEED);
            for (var entry = 0; entry < entries; entry++) {
                zip.putNextEntry(new ZipEntry(String.valueOf(entry)));
                for (var left = size; left > 0; left -= block.length)
                    zip.write(block, 0, Math.min(left, block.length));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static void assertFailure(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable action, Reason reason) {
        assertThatThrownBy(action)
                .isInstanceOfSatisfying(
                        TextExtractionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(reason));
    }
}
