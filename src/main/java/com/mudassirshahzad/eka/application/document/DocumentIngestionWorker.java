package com.mudassirshahzad.eka.application.document;

import com.mudassirshahzad.eka.application.event.DocumentIndexedEvent;
import com.mudassirshahzad.eka.application.event.DocumentParsedEvent;
import com.mudassirshahzad.eka.application.shared.DomainEventPublisher;
import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.DocumentId;
import com.mudassirshahzad.eka.domain.document.DocumentParser;
import com.mudassirshahzad.eka.domain.document.DocumentRepository;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import com.mudassirshahzad.eka.domain.document.ParsedDocument;
import com.mudassirshahzad.eka.domain.document.SupportedFormat;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Executes the heavy document-ingestion pipeline (parse → store → chunk → embed → index)
 * asynchronously on the {@code ingestionExecutor} pool, persisting each {@link Document} status
 * transition so callers polling {@code GET /api/v1/documents/{id}} observe progress and any
 * failure reason.
 */
@Slf4j
@Service
public class DocumentIngestionWorker {

    private final DocumentRepository         documentRepository;
    private final DocumentApplicationService documentService;
    private final FileStorage                fileStorage;
    private final DocumentParser             documentParser;
    private final ChunkingService            chunkingService;
    private final EmbeddingService           embeddingService;
    private final ChunkApplicationService    chunkApplicationService;
    private final DocumentIndexingService    documentIndexingService;
    private final DomainEventPublisher       eventPublisher;
    private final MeterRegistry              meterRegistry;

    @Autowired
    public DocumentIngestionWorker(
            DocumentRepository documentRepository,
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(documentRepository, documentService, fileStorage, documentParser, chunkingService,
                embeddingService, chunkApplicationService, documentIndexingService, eventPublisher,
                meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null);
    }

    public DocumentIngestionWorker(
            DocumentRepository documentRepository,
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher) {
        this(documentRepository, documentService, fileStorage, documentParser, chunkingService,
                embeddingService, chunkApplicationService, documentIndexingService, eventPublisher,
                (MeterRegistry) null);
    }

    public DocumentIngestionWorker(
            DocumentRepository documentRepository,
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher,
            MeterRegistry meterRegistry) {
        this.documentRepository      = documentRepository;
        this.documentService         = documentService;
        this.fileStorage             = fileStorage;
        this.documentParser          = documentParser;
        this.chunkingService         = chunkingService;
        this.embeddingService        = embeddingService;
        this.chunkApplicationService = chunkApplicationService;
        this.documentIndexingService = documentIndexingService;
        this.eventPublisher          = eventPublisher;
        this.meterRegistry           = meterRegistry;
    }

    @Async("ingestionExecutor")
    public CompletableFuture<Void> ingestAsync(DocumentId documentId, byte[] content, SupportedFormat format) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalStateException("Document not found for ingestion: " + documentId));
        ingest(document, content, format);
        return CompletableFuture.completedFuture(null);
    }

    public Document ingest(Document document, byte[] content, SupportedFormat format) {
        long startNano = System.nanoTime();
        try {
            document.startParsing();
            document = documentService.updateDocument(document);

            ParsedDocument parsed = documentParser.parse(content, format);
            log.debug("Parsed document: id={} status={} chars={}",
                    document.getId(), parsed.status(), parsed.metadata().characterCount());

            String rawPath = rawRelativePath(document);
            fileStorage.store(rawPath, content);

            String parsedPath = parsedRelativePath(document);
            fileStorage.store(parsedPath, parsed.extractedText().getBytes(StandardCharsets.UTF_8));

            document.assignContentPath(rawPath);
            document.assignParsedTextPath(parsedPath);

            document.startChunking();
            document = documentService.updateDocument(document);

            List<Chunk> chunks = chunkingService.chunk(parsed, document.getId(), document.getTenantId());
            log.debug("Chunked document: id={} chunks={}", document.getId(), chunks.size());

            document.startEmbedding();
            document = documentService.updateDocument(document);

            List<EmbeddedChunk> embeddedChunks = embeddingService.embed(chunks);
            List<EmbeddedChunk> savedEmbeddedChunks = chunkApplicationService.saveAll(embeddedChunks);
            List<Chunk> indexedChunks = documentIndexingService.index(savedEmbeddedChunks);

            document.markIndexed(indexedChunks.size());
            document = documentService.updateDocument(document);

            eventPublisher.publish(new DocumentParsedEvent(
                    document.getId(), document.getTenantId(), parsed.detectedFormat(), parsedPath));
            eventPublisher.publish(new DocumentIndexedEvent(
                    document.getId(), document.getTenantId(), indexedChunks.size()));

            log.info("Document fully ingested: id={} filename={} chunks={} status={}",
                    document.getId(), document.getFilename(),
                    indexedChunks.size(), document.getStatus());
            if (meterRegistry != null) {
                meterRegistry.timer("eka.ingestion.duration", "status", "success")
                        .record(System.nanoTime() - startNano, TimeUnit.NANOSECONDS);
            }
            return document;
        } catch (RuntimeException ex) {
            log.error("Document ingestion failed: id={} filename={} lastStatus={}",
                    document.getId(), document.getFilename(), document.getStatus(), ex);
            if (meterRegistry != null) {
                meterRegistry.counter("eka.ingestion.failures").increment();
                meterRegistry.timer("eka.ingestion.duration", "status", "failed")
                        .record(System.nanoTime() - startNano, TimeUnit.NANOSECONDS);
            }
            document.markFailed(ex.getMessage());
            documentService.updateDocument(document);
            return document;
        }
    }

    static String rawRelativePath(Document document) {
        String ext = document.getFormat().name().toLowerCase(Locale.ROOT);
        return document.getTenantId().value() + "/"
             + document.getId().value() + "/raw/"
             + document.getId().value() + "." + ext;
    }

    static String parsedRelativePath(Document document) {
        return document.getTenantId().value() + "/"
             + document.getId().value() + "/parsed.txt";
    }
}
