package dev.secondbrain.documents;

import dev.secondbrain.events.EventEnvelope;
import dev.secondbrain.events.EventHandler;
import dev.secondbrain.events.EventPublisher;
import dev.secondbrain.events.EventRetryService;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Optional;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({OriginalCleanupProperties.class, OcrProperties.class})
@ConditionalOnProperty(
        name = "secondbrain.events.enabled",
        havingValue = "true",
        matchIfMissing = true)
class DocumentConfiguration {
    @Bean
    DocumentCleanupService documentCleanupService(
            JdbcDocumentRepository documents,
            EventRetryService retries,
            ObjectProvider<EventHandler> handlers,
            @Value("${secondbrain.events.polling-enabled:true}") boolean polling,
            PlatformTransactionManager transactions,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new DocumentCleanupService(
                documents,
                retries,
                () -> handlers.orderedStream().toList(),
                polling,
                transactions,
                clock,
                telemetry);
    }

    @Bean
    DocumentProcessingService documentProcessingService(
            JdbcClient jdbc,
            JdbcDocumentRepository documents,
            EventRetryService retries,
            ObjectProvider<EventHandler> handlers,
            @Value("${secondbrain.events.polling-enabled:true}") boolean polling,
            PlatformTransactionManager transactions,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new DocumentProcessingService(
                new JdbcProcessingRepository(jdbc),
                documents,
                retries,
                () -> handlers.orderedStream().toList(),
                polling,
                transactions,
                clock,
                telemetry);
    }

    @Bean
    DocumentIndexingService documentIndexingService(
            JdbcIndexingRepository indexes,
            EventPublisher events,
            PlatformTransactionManager transactions,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new DocumentIndexingService(indexes, events, transactions, clock, telemetry);
    }

    @Bean
    @ConditionalOnProperty(
            name = "secondbrain.documents.indexing.enabled",
            havingValue = "true",
            matchIfMissing = true)
    DocumentIndexingHandler documentIndexingHandler(DocumentIndexingService indexing) {
        return new DocumentIndexingHandler(indexing);
    }

    @Bean
    @ConditionalOnProperty(
            name = {
                "secondbrain.documents.indexing.enabled",
                "secondbrain.documents.indexing.passages.enabled"
            },
            havingValue = "true",
            matchIfMissing = true)
    DocumentPassageHandler documentPassageHandler(
            JdbcIndexingRepository indexes,
            DocumentPassageHandler.Stage stage,
            PlatformTransactionManager transactions) {
        return new DocumentPassageHandler(indexes, stage, transactions);
    }

    @Bean
    @ConditionalOnMissingBean(DocumentPassageHandler.Stage.class)
    @ConditionalOnProperty(
            name = {
                "secondbrain.documents.indexing.enabled",
                "secondbrain.documents.indexing.passages.enabled"
            },
            havingValue = "true",
            matchIfMissing = true)
    DocumentPassagePreparation documentPassagePreparation(
            JdbcExtractedTextRepository texts,
            JdbcPassageRepository passages,
            EventPublisher events,
            Clock clock) {
        return new DocumentPassagePreparation(
                texts, new PassageSplitter(), passages, events, clock);
    }

    @Bean
    EventEnvelope.Type passagesPreparedEventType() {
        // Remains known and retained while the opt-in embedding consumer is disabled.
        return PassagesPreparedEvent.TYPE;
    }

    @Bean
    EventEnvelope.Type indexPublishedEventType() {
        return IndexPublishedEvent.TYPE;
    }

    @Bean
    EventEnvelope.Type indexPublicationRequestedEventType() {
        return IndexPublicationRequestedEvent.TYPE;
    }

    @Bean
    @ConditionalOnProperty(
            name = {
                "secondbrain.documents.indexing.enabled",
                "secondbrain.documents.indexing.reconcile-enabled"
            },
            havingValue = "true",
            matchIfMissing = true)
    DocumentIndexingReconciliation documentIndexingReconciliation(
            JdbcIndexingRepository indexes,
            DocumentIndexingService indexing,
            EventPublisher events,
            ObjectProvider<DocumentPassageHandler> passages,
            ObjectProvider<DocumentEmbeddingHandler> embeddings,
            ObjectProvider<DocumentIndexPublication> publication,
            @Value("${secondbrain.documents.indexing.reprepare-passages:false}")
                    boolean reprepare) {
        return new DocumentIndexingReconciliation(
                indexes, indexing, events, passages, embeddings, publication, reprepare);
    }

    @Bean
    EventEnvelope.Type reindexRequestedEventType() {
        // Remains known while passage consumption is paused.
        return ReindexRequestedEvent.TYPE;
    }

    @Bean
    @ConditionalOnProperty(
            name = "secondbrain.documents.extraction.enabled",
            havingValue = "true",
            matchIfMissing = true)
    DocumentExtractionHandler documentExtractionHandler(
            JdbcDocumentRepository documents,
            DocumentTextExtractionService extraction,
            DocumentExtractionCompletion completion,
            ObjectProvider<PdfOcr> ocr,
            Clock clock) {
        return new DocumentExtractionHandler(
                documents,
                extraction,
                completion,
                Optional.ofNullable(ocr.getIfAvailable()),
                clock);
    }

    /** Local Tesseract; a test or another engine can replace it with its own bean. */
    @Bean
    @ConditionalOnMissingBean(OcrEngine.class)
    @ConditionalOnProperty(
            name = "secondbrain.ocr.enabled",
            havingValue = "true",
            matchIfMissing = true)
    OcrEngine tesseractOcrEngine(OcrProperties settings) {
        return new TesseractOcrEngine(
                settings.command(), settings.languages(), settings.pageTimeout());
    }

    @Bean
    @ConditionalOnProperty(
            name = "secondbrain.ocr.enabled",
            havingValue = "true",
            matchIfMissing = true)
    PdfOcr pdfOcr(
            OriginalFileStore originals,
            OcrEngine engine,
            org.springframework.jdbc.core.simple.JdbcClient jdbc,
            OcrProperties settings) {
        return new PdfOcr(originals, engine, new JdbcOcrPageRepository(jdbc), settings);
    }

    @Bean
    @ConditionalOnProperty(
            name = {
                "secondbrain.documents.extraction.enabled",
                "secondbrain.documents.extraction.reconcile-enabled"
            },
            havingValue = "true",
            matchIfMissing = true)
    DocumentExtractionReconciliation documentExtractionReconciliation(EventPublisher events) {
        return new DocumentExtractionReconciliation(events);
    }

    @Bean
    @ConditionalOnProperty(
            name = "secondbrain.documents.deletion.enabled",
            havingValue = "true",
            matchIfMissing = true)
    DocumentDeletionHandler documentDeletionHandler(
            JdbcDocumentRepository documents,
            OriginalFileStore originals,
            EventPublisher events,
            PlatformTransactionManager transactions) {
        return new DocumentDeletionHandler(documents, originals, events, transactions);
    }

    @Bean
    @ConditionalOnProperty(
            name = {
                "secondbrain.documents.deletion.enabled",
                "secondbrain.documents.deletion.reconcile-enabled"
            },
            havingValue = "true",
            matchIfMissing = true)
    DocumentDeletionReconciliation documentDeletionReconciliation(EventPublisher events) {
        return new DocumentDeletionReconciliation(events);
    }

    @Bean
    DocumentDeletionService documentDeletionService(
            JdbcDocumentRepository documents,
            EventPublisher events,
            PlatformTransactionManager transactions,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new DocumentDeletionService(documents, events, transactions, clock, telemetry);
    }

    @Bean
    EventEnvelope.Type documentDeletionRequestedEventType() {
        // Remains known when cleanup is disabled, preserving requests for later reconciliation.
        return DocumentDeletionRequestedEvent.TYPE;
    }

    @Bean
    OriginalDocumentService originalDocumentService(
            JdbcDocumentRepository documents, OriginalFileStore originalFileStore) {
        return new OriginalDocumentService(documents, originalFileStore);
    }

    @Bean
    DocumentInspectionService documentInspectionService(
            JdbcDocumentRepository documents,
            JdbcExtractedTextRepository texts,
            PlatformTransactionManager transactions) {
        return new DocumentInspectionService(documents, texts, transactions);
    }

    @Bean
    DocumentTelemetry documentTelemetry(MeterRegistry meters, ObservationRegistry observations) {
        return new DocumentTelemetry(meters, observations);
    }

    @Bean
    DocumentCleanupBacklogMetrics documentCleanupBacklogMetrics(
            JdbcDocumentRepository documents, MeterRegistry meters, Clock clock) {
        return new DocumentCleanupBacklogMetrics(documents, meters, clock);
    }

    @Bean
    @ConditionalOnProperty(
            name = "secondbrain.documents.cleanup.enabled",
            havingValue = "true",
            matchIfMissing = true)
    OriginalFileReconciler originalFileReconciler(
            OriginalFileStore originals,
            JdbcDocumentRepository documents,
            OriginalCleanupProperties settings,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new OriginalFileReconciler(originals, documents, settings, clock, telemetry);
    }

    @Bean
    JdbcDocumentRepository jdbcDocumentRepository(JdbcClient jdbc) {
        return new JdbcDocumentRepository(jdbc);
    }

    @Bean
    JdbcExtractedTextRepository jdbcExtractedTextRepository(
            JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcExtractedTextRepository(jdbc, transactionManager);
    }

    @Bean
    JdbcIndexingRepository jdbcIndexingRepository(JdbcClient jdbc) {
        return new JdbcIndexingRepository(jdbc);
    }

    @Bean
    JdbcEmbeddingRepository jdbcEmbeddingRepository(
            JdbcClient jdbc,
            JdbcIndexingRepository indexes,
            PlatformTransactionManager transactions) {
        return new JdbcEmbeddingRepository(jdbc, indexes, transactions);
    }

    @Bean
    JdbcPassageRepository jdbcPassageRepository(
            JdbcTemplate jdbc,
            JdbcIndexingRepository indexes,
            PlatformTransactionManager transactions) {
        return new JdbcPassageRepository(jdbc, indexes, transactions);
    }

    @Bean
    DocumentTextExtractionService documentTextExtractionService(
            OriginalFileStore originals, DocumentUploadPolicy uploadPolicy, Clock clock) {
        var text = new Utf8TextExtractor(uploadPolicy.maximumUploadBytes());
        return new DocumentTextExtractionService(
                originals,
                text,
                // Up to 1,000 pages, so a long scanned book reaches text recognition.
                new PdfTextExtractor(
                        new PdfTextExtractor.Limits(
                                Math.min(
                                        uploadPolicy.maximumUploadBytes(),
                                        PdfTextExtractor.MAXIMUM_INPUT_BYTES),
                                1_000,
                                1_000_000,
                                1_000_000,
                                java.time.Duration.ofSeconds(15)),
                        clock),
                new HtmlTextExtractor(text),
                // Zipped formats compress their XML well; allow decompressed content larger than
                // the upload.
                new DocxTextExtractor(4 * uploadPolicy.maximumUploadBytes()),
                new OdtTextExtractor(4 * uploadPolicy.maximumUploadBytes()),
                new EpubTextExtractor(4 * uploadPolicy.maximumUploadBytes()),
                new PptxTextExtractor(4 * uploadPolicy.maximumUploadBytes()),
                new XlsxTextExtractor(4 * uploadPolicy.maximumUploadBytes()),
                clock);
    }

    @Bean
    EventEnvelope.Type documentAcceptedEventType() {
        return DocumentAcceptedEvent.TYPE;
    }

    @Bean
    EventEnvelope.Type textExtractedEventType() {
        return TextExtractedEvent.TYPE;
    }

    @Bean
    DocumentExtractionCompletion documentExtractionCompletion(
            JdbcDocumentRepository documents,
            JdbcExtractedTextRepository texts,
            EventPublisher events,
            Clock clock,
            PlatformTransactionManager transactions) {
        return new DocumentExtractionCompletion(documents, texts, events, clock, transactions);
    }

    @Bean
    DocumentAcceptanceService documentAcceptanceService(
            DocumentUploadPolicy uploadPolicy,
            OriginalFileStore originalFileStore,
            JdbcDocumentRepository documentRepository,
            EventPublisher eventPublisher,
            PlatformTransactionManager transactionManager,
            Clock clock,
            DocumentTelemetry telemetry) {
        return new DocumentAcceptanceService(
                uploadPolicy,
                originalFileStore,
                documentRepository,
                eventPublisher,
                new TransactionTemplate(transactionManager),
                clock,
                telemetry);
    }
}
