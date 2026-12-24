package dev.secondbrain.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.secondbrain.documents.DocumentAcceptanceService;
import dev.secondbrain.documents.DocumentInspectionService;
import dev.secondbrain.documents.DocumentInspectionService.DocumentSummary;
import dev.secondbrain.documents.DocumentInspectionService.LibraryPage;
import dev.secondbrain.documents.DocumentProcessingService;
import dev.secondbrain.documents.ExtractionState;
import dev.secondbrain.documents.UploadRejectedException;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@WebMvcTest(
        controllers = {LibraryController.class, DocumentUploadFormController.class},
        properties = "secondbrain.documents.max-upload-size=2KB")
@ExtendWith(OutputCaptureExtension.class)
class LibraryControllerTest {

    private final MockMvc mvc;
    @MockitoBean private DocumentAcceptanceService acceptanceService;
    @MockitoBean private DocumentInspectionService inspection;
    @MockitoBean private DocumentProcessingService processing;

    @BeforeEach
    void emptyLibrary() {
        when(inspection.list(anyInt())).thenReturn(new LibraryPage(List.of(), 0, false));
        when(inspection.listFolder(anyInt(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new LibraryPage(List.of(), 0, false));
    }

    @Autowired
    LibraryControllerTest(MockMvc mvc) {
        this.mvc = mvc;
    }

    @Test
    void rendersCurrentSearchProgressRetryAndCleanupWithoutHiddenNames(CapturedOutput output)
            throws Exception {
        var id = UUID.randomUUID();
        var delivery = UUID.randomUUID();
        when(inspection.listFolder(0, java.util.Optional.empty()))
                .thenReturn(
                        new LibraryPage(
                                List.of(
                                        new DocumentSummary(
                                                id,
                                                "<script>private-note</script>",
                                                ExtractionState.EXTRACTED,
                                                Instant.EPOCH)),
                                0,
                                false));
        when(processing.read(Set.of(id)))
                .thenReturn(
                        Map.of(
                                id,
                                new DocumentProcessingService.Progress(
                                        DocumentProcessingService.Stage.EMBEDDINGS,
                                        DocumentProcessingService.State.FAILED,
                                        "Check configuration before retrying.",
                                        10,
                                        4,
                                        2,
                                        Optional.of(
                                                new DocumentProcessingService.Retry(delivery, 1)),
                                        Optional.empty())));
        when(processing.cleanup()).thenReturn(new DocumentProcessingService.Cleanup(1, 2));
        var html =
                mvc.perform(MockMvcRequestBuilders.get("/library"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(html)
                .contains(
                        "Preparing search",
                        "Failed",
                        "Retry processing",
                        "Deleted-document cleanup",
                        "Refresh status",
                        "&lt;script&gt;private-note",
                        // Safari drops list semantics from unstyled flex lists.
                        "class=\"document-list document-grid\" id=\"document-cards\" role=\"list\"",
                        // Cards with a display-only type label; filtering is hidden until
                        // library.js runs, so it is never required.
                        "class=\"document-card\"",
                        "class=\"type-badge\"",
                        "data-filter hidden",
                        "aria-controls=\"document-cards\"",
                        "src=\"/js/library-")
                .doesNotContain("<script>", "100%", "documents.embed-passages");
        Assertions.assertThat(output).doesNotContain("private-note");
    }

    @Test
    void rendersAnEmptyLibraryWithoutDocumentLinksOrPagination() throws Exception {
        var html =
                mvc.perform(MockMvcRequestBuilders.get("/library"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(html)
                .contains("Your documents", "No documents on this page.")
                .doesNotContain("href=\"/documents/", "aria-label=\"Document pages\"");
        verify(inspection).listFolder(0, java.util.Optional.empty());
    }

    @Test
    void rendersEscapedNamesStatesAndDetailLinksWithoutLoggingNames(CapturedOutput output)
            throws Exception {
        var id = UUID.randomUUID();
        when(inspection.listFolder(0, java.util.Optional.empty()))
                .thenReturn(
                        new LibraryPage(
                                List.of(
                                        new DocumentSummary(
                                                id,
                                                "sentinel-private-<script>alert(1)</script>.md",
                                                ExtractionState.EXTRACTED,
                                                Instant.parse("2026-01-01T00:00:00Z"))),
                                0,
                                false));
        var html =
                mvc.perform(MockMvcRequestBuilders.get("/library"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(html)
                .contains(
                        "href=\"/documents/" + id + "\"",
                        "Text ready",
                        "href=\"/documents/" + id + "/delete\"",
                        "aria-label=\"Delete sentinel-private-&lt;script&gt;alert(1)&lt;/script&gt;.md\"",
                        "sentinel-private-&lt;script&gt;alert(1)&lt;/script&gt;.md",
                        "datetime=\"2026-01-01T00:00:00Z\"")
                .doesNotContain("<script>", "No documents on this page.", "rel=\"next\"");
        Assertions.assertThat(output.getAll()).doesNotContain("sentinel-private");
    }

    @Test
    void linksAdjacentPagesAndStopsAtTheLastPage() throws Exception {
        when(inspection.listFolder(1, java.util.Optional.empty()))
                .thenReturn(new LibraryPage(List.of(), 1, true));
        var middle =
                mvc.perform(MockMvcRequestBuilders.get("/library").param("page", "1"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(middle)
                .contains(
                        "rel=\"prev\"",
                        "href=\"/library?page=0\"",
                        "rel=\"next\"",
                        "href=\"/library?page=2\"",
                        "Page 2");
        when(inspection.listFolder(2, java.util.Optional.empty()))
                .thenReturn(new LibraryPage(List.of(), 2, false));
        var last =
                mvc.perform(MockMvcRequestBuilders.get("/library").param("page", "2"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(last)
                .contains("href=\"/library?page=1\"")
                .doesNotContain("rel=\"next\"");
        verify(inspection).listFolder(1, java.util.Optional.empty());
        verify(inspection).listFolder(2, java.util.Optional.empty());
    }

    @Test
    void rejectsInvalidPagesBeforeReadingDocuments() throws Exception {
        for (var page : List.of("-1", "sentinel-private-query", "2147483648")) {
            var body =
                    mvc.perform(MockMvcRequestBuilders.get("/library").param("page", page))
                            .andExpect(status().isBadRequest())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            Assertions.assertThat(body)
                    .contains("Use a non-negative page number.", "Check the request");
        }
        verifyNoInteractions(inspection);
    }

    @Test
    void reportsUnavailableStorageWithoutExposingItsCause(CapturedOutput output) throws Exception {
        when(inspection.listFolder(0, java.util.Optional.empty()))
                .thenThrow(new DataAccessResourceFailureException("sentinel-private-path"));
        var body =
                mvc.perform(MockMvcRequestBuilders.get("/library"))
                        .andExpect(status().isServiceUnavailable())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(body)
                .contains("Documents are temporarily unavailable. Try again later.");
        Assertions.assertThat(output.getAll()).doesNotContain("sentinel-private");
    }

    @Test
    void rendersTheNativeUploadFormWithConfiguredGuidance() throws Exception {
        var response =
                mvc.perform(MockMvcRequestBuilders.get("/library"))
                        .andExpect(MockMvcResultMatchers.status().isOk())
                        .andExpect(
                                MockMvcResultMatchers.content()
                                        .contentTypeCompatibleWith(MediaType.TEXT_HTML))
                        .andExpect(MockMvcResultMatchers.view().name("library"))
                        .andReturn()
                        .getResponse();

        Assertions.assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "Document library",
                        "Add a document",
                        "action=\"/documents/upload\"",
                        "enctype=\"multipart/form-data\"",
                        "method=\"post\"",
                        "name=\"file\"",
                        "accept=\".pdf,.docx,.pptx,.xlsx,.odt,.epub,.html,.htm,.md,.markdown,.txt,",
                        "Supported formats: .pdf, .docx, .pptx, .xlsx, .odt, .epub, .html",
                        "Scanned PDFs are read with text recognition on this computer",
                        "encrypted PDFs and legacy .doc, .ppt and .xls files are unsupported",
                        "aria-describedby=\"upload-help\"",
                        "2KB",
                        "Upload document",
                        "multiple required",
                        "data-drop-zone",
                        "src=\"/js/upload-")
                .contains(
                        "href=\"/css/app-",
                        "<meta name=\"color-scheme\" content=\"light dark\">",
                        // Shared shell: skip link, navigation with the current page marked.
                        "class=\"skip-link\" href=\"#content\"",
                        "<main id=\"content\">",
                        "<nav class=\"nav\" aria-label=\"Main\">",
                        "href=\"/library\" aria-current=\"page\"",
                        "src=\"/js/app-",
                        // The "Two minds" icon in the tab and the sidebar.
                        "<link rel=\"icon\" href=\"/favicon-",
                        "rel=\"apple-touch-icon\"",
                        "<svg class=\"brand-mark\"",
                        "id=\"nav-drawer\"",
                        // Palette, shortcut help and toast stack: native dialogs and a manual
                        // popover, inert until app.js opens them.
                        "<dialog class=\"palette\" id=\"command-palette\" closedby=\"any\"",
                        "role=\"combobox\"",
                        "role=\"listbox\"",
                        "data-href=\"/library\"",
                        "data-action=\"shortcuts\"",
                        "aria-keyshortcuts=\"Control+K Meta+K\"",
                        "<dialog class=\"shortcuts\" id=\"shortcuts-dialog\"",
                        "<form method=\"dialog\"><button autofocus>Close</button></form>",
                        "id=\"toasts\" popover=\"manual\" aria-label=\"Notifications\"",
                        "src=\"/js/forms-")
                .doesNotContain("0 documents", "Your library is empty.", "th:href");

        mvc.perform(MockMvcRequestBuilders.get("/css/app.css"))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.content().contentTypeCompatibleWith("text/css"));
        mvc.perform(MockMvcRequestBuilders.get("/js/forms.js"))
                .andExpect(status().isOk())
                .andExpect(
                        MockMvcResultMatchers.content()
                                .contentTypeCompatibleWith("text/javascript"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"md", "pdf"})
    void redirectsAcceptedDocumentsAndShowsOneTimeQueuedFeedback(
            String extension, CapturedOutput output) throws Exception {
        var filename = "sentinel-private-name." + extension;
        var correlationId = UUID.randomUUID();
        var receipt =
                new DocumentAcceptanceService.Receipt(UUID.randomUUID(), ExtractionState.QUEUED);
        var bytes = "sentinel-private-content".getBytes(StandardCharsets.UTF_8);
        when(acceptanceService.accept(
                        eq(filename),
                        eq((long) bytes.length),
                        any(InputStream.class),
                        eq(correlationId),
                        eq(java.util.Optional.empty())))
                .thenAnswer(
                        invocation -> {
                            Assertions.assertThat(
                                            ((InputStream) invocation.getArgument(2))
                                                    .readAllBytes())
                                    .containsExactly(bytes);
                            return receipt;
                        });
        var result =
                mvc.perform(
                                multipart("/documents/upload")
                                        .file(
                                                new MockMultipartFile(
                                                        "file",
                                                        filename,
                                                        extension.equals("pdf")
                                                                ? "application/pdf"
                                                                : "text/markdown",
                                                        bytes))
                                        .header("X-Correlation-ID", correlationId))
                        .andExpect(status().isSeeOther())
                        .andExpect(redirectedUrl("/library"))
                        .andExpect(flash().attribute("uploadReceipt", receipt))
                        .andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        Assertions.assertThat(session).isNotNull();
        var firstPage =
                mvc.perform(MockMvcRequestBuilders.get("/library").session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        // A one-time message: shown as a toast with JavaScript, an ordinary notice without it.
        Assertions.assertThat(firstPage)
                .contains(
                        "Saved and queued",
                        "Status: <strong>Queued</strong>",
                        "role=\"status\" data-toast");
        var refreshedPage =
                mvc.perform(MockMvcRequestBuilders.get("/library").session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(refreshedPage).doesNotContain("Saved and queued");
        verify(acceptanceService)
                .accept(
                        eq(filename),
                        eq((long) bytes.length),
                        any(InputStream.class),
                        eq(correlationId),
                        eq(java.util.Optional.empty()));
        Assertions.assertThat(output.getOut()).doesNotContain("sentinel-private");
    }

    @Test
    void redirectsEachValidationFailureToSafeBrowserFeedback() throws Exception {
        for (var reason : UploadRejectedException.Reason.values()) {
            doThrow(new UploadRejectedException(reason))
                    .when(acceptanceService)
                    .accept(any(), anyLong(), any(), any(), any());
            var result =
                    mvc.perform(multipart("/documents/upload").file(file()))
                            .andExpect(status().isSeeOther())
                            .andExpect(redirectedUrl("/library"))
                            .andExpect(flash().attribute("uploadError", reason.message()))
                            .andReturn();
            var page =
                    mvc.perform(
                                    MockMvcRequestBuilders.get("/library")
                                            .flashAttrs(result.getFlashMap()))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            Assertions.assertThat(page)
                    .contains("role=\"alert\"", reason.message())
                    .doesNotContain("sentinel-private");
        }
    }

    @Test
    void redirectsMissingAndRepeatedFilePartsWithoutCallingAcceptance() throws Exception {
        mvc.perform(multipart("/documents/upload"))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/library"))
                .andExpect(flash().attributeExists("uploadError"));
        var tooMany = multipart("/documents/upload");
        for (int i = 0; i < 11; i++) tooMany.file(file());
        mvc.perform(tooMany)
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/library"))
                .andExpect(
                        flash().attribute(
                                        "uploadError",
                                        UploadRejectedException.Reason.TOO_MANY_FILES.message()));
        verifyNoInteractions(acceptanceService);
    }

    @Test
    void acceptsEachFileOfABatchOnItsOwnAndReportsEveryOutcome(CapturedOutput output)
            throws Exception {
        var saved = UUID.randomUUID();
        when(acceptanceService.accept(eq("good.md"), anyLong(), any(), any(), any()))
                .thenReturn(new DocumentAcceptanceService.Receipt(saved, ExtractionState.QUEUED));
        when(acceptanceService.accept(eq("<b>bad</b>.exe"), anyLong(), any(), any(), any()))
                .thenThrow(
                        new UploadRejectedException(
                                UploadRejectedException.Reason.UNSUPPORTED_TYPE));
        when(acceptanceService.accept(eq("broken.txt"), anyLong(), any(), any(), any()))
                .thenThrow(new IOException("sentinel-private-storage"));
        var result =
                mvc.perform(
                                multipart("/documents/upload")
                                        .file(named("<b>bad</b>.exe"))
                                        .file(named("good.md"))
                                        .file(named("broken.txt")))
                        .andExpect(status().isSeeOther())
                        .andExpect(redirectedUrl("/library"))
                        .andExpect(flash().attributeExists("uploadResults"))
                        .andReturn();
        verify(acceptanceService, times(3)).accept(any(), anyLong(), any(), any(), any());
        var page =
                mvc.perform(MockMvcRequestBuilders.get("/library").flashAttrs(result.getFlashMap()))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(page)
                .contains(
                        "1 of 3 files saved",
                        "href=\"/documents/" + saved + "\"",
                        "Saved and queued",
                        "&lt;b&gt;bad&lt;/b&gt;.exe",
                        UploadRejectedException.Reason.UNSUPPORTED_TYPE.message(),
                        "This file could not be saved. Try again later.")
                .doesNotContain("<b>bad", "sentinel-private");
        Assertions.assertThat(output.getOut()).doesNotContain("sentinel-private", "good.md");
    }

    private static MockMultipartFile named(String name) {
        return new MockMultipartFile("file", name, "text/plain", new byte[] {1});
    }

    @Test
    void rendersStorageAndDatabaseFailuresWithoutPrivateMessages(CapturedOutput output)
            throws Exception {
        for (var failure :
                new Exception[] {
                    new IOException("sentinel-private-storage"),
                    new DataAccessResourceFailureException("sentinel-private-database")
                }) {
            doThrow(failure).when(acceptanceService).accept(any(), anyLong(), any(), any(), any());
            var result =
                    mvc.perform(multipart("/documents/upload").file(file()))
                            .andExpect(status().isSeeOther())
                            .andExpect(redirectedUrl("/library"))
                            .andExpect(
                                    flash().attribute(
                                                    "uploadError",
                                                    "The upload could not be completed. Try again later."))
                            .andReturn();
            var page =
                    mvc.perform(
                                    MockMvcRequestBuilders.get("/library")
                                            .flashAttrs(result.getFlashMap()))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            Assertions.assertThat(page)
                    .contains("Upload could not be completed")
                    .doesNotContain("sentinel-private");
        }
        Assertions.assertThat(output.getOut()).doesNotContain("sentinel-private");
    }

    @Test
    void escapesFeedbackTextBeforeRenderingIt() throws Exception {
        var page =
                mvc.perform(
                                MockMvcRequestBuilders.get("/library")
                                        .flashAttr(
                                                "uploadError", "<script>alert('example')</script>"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        Assertions.assertThat(page).contains("&lt;script&gt;").doesNotContain("<script>");
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile(
                "file", "sentinel-private-name.txt", "text/plain", new byte[] {1});
    }

    @Test
    void redirectsMultipartLimitFailuresToTheForm() throws Exception {
        var file =
                new MockMultipartFile("file", "notes.txt", "text/plain", new byte[] {1}) {
                    @Override
                    public InputStream getInputStream() {
                        throw new MaxUploadSizeExceededException(1);
                    }
                };
        mvc.perform(multipart("/documents/upload").file(file))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/library"))
                .andExpect(
                        flash().attribute(
                                        "uploadError",
                                        UploadRejectedException.Reason.FILE_TOO_LARGE.message()));
        verifyNoInteractions(acceptanceService);
    }

    @Test
    void correlatesTheResponseAndJsonLogWithoutRequestContent(CapturedOutput output)
            throws Exception {
        String id = UUID.randomUUID().toString();
        mvc.perform(
                        MockMvcRequestBuilders.get("/library")
                                .header("X-Correlation-ID", id)
                                .header("Authorization", "Bearer sentinel-private-credential")
                                .queryParam("q", "sentinel-private-query"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.header().string("X-Correlation-ID", id));

        var lines =
                output.getOut()
                        .lines()
                        .filter(line -> line.contains(id) && line.contains("http_request"))
                        .toList();
        Assertions.assertThat(lines).hasSize(1);
        var entry = JsonMapper.builder().build().readTree(lines.getFirst());
        Assertions.assertThat(entry.get("correlation_id").asString()).isEqualTo(id);
        Assertions.assertThat(entry.get("operation").asString()).isEqualTo("http_request");
        Assertions.assertThat(entry.get("outcome").asString()).isEqualTo("completed");
        Assertions.assertThat(entry.get("status").asInt()).isEqualTo(200);
        Assertions.assertThat(entry.get("duration_ms").asLong()).isNotNegative();
        Assertions.assertThat(output.getOut()).doesNotContain("sentinel-private");
        Assertions.assertThat(MDC.get("correlation_id")).isNull();
    }
}
