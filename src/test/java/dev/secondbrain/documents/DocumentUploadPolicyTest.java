package dev.secondbrain.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.secondbrain.documents.UploadRejectedException.Reason;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class DocumentUploadPolicyTest {
    private static final long MAXIMUM_BYTES = 10 * 1024 * 1024;
    private final DocumentUploadPolicy policy =
            new DocumentUploadPolicy(DataSize.ofBytes(MAXIMUM_BYTES));

    @Test
    void acceptsSupportedExtensionsCaseInsensitivelyWithinLimit() {
        assertThat(policy.validate("notes.txt", 1)).isEqualTo(DocumentType.TXT);
        assertThat(policy.validate("notes.MD", MAXIMUM_BYTES)).isEqualTo(DocumentType.MARKDOWN);
        assertThat(policy.validate("notes.markdown", 1)).isEqualTo(DocumentType.MARKDOWN);
        assertThat(policy.validate("notes.PDF", MAXIMUM_BYTES)).isEqualTo(DocumentType.PDF);
        assertThat(policy.validate("report.DOCX", 1)).isEqualTo(DocumentType.DOCX);
        assertThat(policy.validate("report.ODT", 1)).isEqualTo(DocumentType.ODT);
        assertThat(policy.validate("book.EPUB", 1)).isEqualTo(DocumentType.EPUB);
        assertThat(policy.validate("slides.PPTX", 1)).isEqualTo(DocumentType.PPTX);
        assertThat(policy.validate("table.XLSX", 1)).isEqualTo(DocumentType.XLSX);
        assertThat(policy.validate("page.html", 1)).isEqualTo(DocumentType.HTML);
        assertThat(policy.validate("page.htm", 1)).isEqualTo(DocumentType.HTML);
    }

    @Test
    void storesTheUtf8TextFamilyAsTextSoItsSyntaxRemainsReferenceText() {
        for (var name :
                new String[] {"data.csv", "data.json", "config.yaml", "app.log", "Main.java"})
            assertThat(policy.validate(name, 1)).as(name).isEqualTo(DocumentType.TXT);
    }

    @Test
    void rejectsMissingNameEmptyOversizedAndUnsupportedFilesWithSafeMessages() {
        assertRejected(null, 1, Reason.MISSING_FILENAME);
        assertRejected("notes.txt", 0, Reason.EMPTY_FILE);
        assertRejected("notes.txt", MAXIMUM_BYTES + 1, Reason.FILE_TOO_LARGE);
        assertRejected("notes.exe", 1, Reason.UNSUPPORTED_TYPE);
        assertRejected("notes", 1, Reason.UNSUPPORTED_TYPE);
        // Legacy binary Office files have no extractor.
        assertRejected("notes.doc", 1, Reason.UNSUPPORTED_TYPE);
        assertRejected("slides.ppt", 1, Reason.UNSUPPORTED_TYPE);
        assertRejected("table.xls", 1, Reason.UNSUPPORTED_TYPE);
        assertThat(Reason.UNSUPPORTED_TYPE.message())
                .contains("Word (.docx)", ".odt", ".epub", ".pptx", ".xlsx");
    }

    @Test
    void boundsFilenameMetadataUsingUtf8AndRejectsNullCharacters() {
        assertThat(policy.validate("é".repeat(510) + ".txt", 1)).isEqualTo(DocumentType.TXT);
        assertRejected("é".repeat(511) + ".txt", 1, Reason.INVALID_FILENAME);
        assertRejected("invalid\0.txt", 1, Reason.INVALID_FILENAME);
    }

    @Test
    void rejectsNonPositiveConfiguredLimit() {
        assertThatThrownBy(() -> new DocumentUploadPolicy(DataSize.ofBytes(0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Maximum upload size must be positive");
    }

    private void assertRejected(String filename, long size, Reason expectedReason) {
        assertThatThrownBy(() -> policy.validate(filename, size))
                .isInstanceOf(UploadRejectedException.class)
                .satisfies(
                        exception ->
                                assertThat(((UploadRejectedException) exception).reason())
                                        .isEqualTo(expectedReason))
                .hasMessageNotContaining("private-sentinel");
    }
}
