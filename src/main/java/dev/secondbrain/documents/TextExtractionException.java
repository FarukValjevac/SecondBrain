package dev.secondbrain.documents;

import java.io.Serial;
import java.util.Objects;

/** Fixed failure vocabulary; the message never contains document content or a storage path. */
final class TextExtractionException extends RuntimeException {
    @Serial private static final long serialVersionUID = 1L;

    private final Reason reason;

    TextExtractionException(Reason reason) {
        this(reason, null);
    }

    TextExtractionException(Reason reason, Throwable cause) {
        super(Objects.requireNonNull(reason, "reason").message, cause);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }

    enum Reason {
        INVALID_ENCODING("The document must use valid UTF-8 encoding."),
        EMPTY_TEXT("The document contains no readable text."),
        INVALID_CONTENT("The document contains a null character."),
        INPUT_TOO_LARGE("The document exceeds the extraction size limit."),
        TOO_MANY_LINES("The document exceeds the extraction line limit."),
        PDF_UNREADABLE("The PDF is corrupt or unsupported."),
        PDF_ENCRYPTED("Encrypted PDFs are not supported."),
        PDF_NO_TEXT("The PDF contains no selectable text, and text recognition is turned off."),
        PDF_PAGE_LIMIT("The PDF exceeds the page limit."),
        PDF_TEXT_LIMIT("The PDF exceeds the extracted text limit."),
        PDF_WORK_LIMIT("The PDF exceeds the processing work limit."),
        PDF_TIME_LIMIT("PDF extraction exceeded its time budget."),
        DOCX_UNREADABLE(
                "The Word document is corrupt, encrypted or not a .docx file. Save it as .docx and"
                        + " upload it again."),
        ODT_UNREADABLE(
                "The OpenDocument text file is corrupt, password-protected or not an .odt file."
                        + " Save it as .odt without a password and upload it again."),
        EPUB_UNREADABLE(
                "The EPUB book is corrupt, incomplete or not an .epub file. Export it as .epub"
                        + " again and upload it."),
        EPUB_ENCRYPTED(
                "The EPUB book is copy-protected (DRM). Upload a copy without copy protection."),
        PPTX_UNREADABLE(
                "The PowerPoint presentation is corrupt, password-protected or not a .pptx file."
                        + " Save it as .pptx without a password and upload it again."),
        XLSX_UNREADABLE(
                "The Excel spreadsheet is corrupt, password-protected or not an .xlsx file."
                        + " Save it as .xlsx without a password and upload it again."),
        OCR_UNAVAILABLE(
                "This PDF is a scan and needs text recognition. Install Tesseract with"
                        + " \"brew install tesseract tesseract-lang\", then select Retry processing."),
        OCR_NO_TEXT("Text recognition found no readable text in this scan."),
        SOURCE_UNAVAILABLE("The original document could not be read."),
        CANCELLED("Text extraction was interrupted.");

        String message() {
            return message;
        }

        private final String message;

        Reason(String message) {
            this.message = message;
        }
    }
}
