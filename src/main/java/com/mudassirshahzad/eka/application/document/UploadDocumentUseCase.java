package com.mudassirshahzad.eka.application.document;

import com.mudassirshahzad.eka.application.event.DocumentIndexedEvent;
import com.mudassirshahzad.eka.application.event.DocumentParsedEvent;
import com.mudassirshahzad.eka.application.shared.ApplicationException;
import com.mudassirshahzad.eka.application.shared.DomainEventPublisher;
import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.DocumentParser;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import com.mudassirshahzad.eka.domain.document.ParsedDocument;
import com.mudassirshahzad.eka.domain.document.SupportedFormat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Deliberately <b>not</b> {@code @Transactional} at the class level (P05.5, ADR HD01). Every
 * DB-touching step below (`documentService.registerDocument`, `chunkApplicationService.saveAll`,
 * `documentService.updateDocument`) calls a separate Spring bean that already carries its own
 * {@code @Transactional} boundary — so each gets its own short-lived transaction/connection, and
 * the slow steps in between (Tika parsing, file I/O, the Ollama embedding call, the Weaviate
 * indexing call) run holding no database connection at all. Before this fix, a single class-level
 * {@code @Transactional} here made all of that participate in one transaction, tying up a pooled
 * HikariCP connection for the entire duration of two external network calls per upload.
 */
@Slf4j
@Service
public class UploadDocumentUseCase {

    static final long DEFAULT_MAX_FILE_BYTES = 104_857_600L;

    private static final Set<String> ALLOWED_SNIFFED_MIMES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/x-tika-ooxml",
            "application/zip",
            "application/msword",
            "application/x-tika-msoffice",
            "text/plain",
            "text/csv",
            "application/csv",
            "text/html",
            "text/markdown",
            "text/x-markdown",
            "application/json",
            "application/xml",
            "text/xml"
    );

    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private final DocumentApplicationService documentService;
    private final FileStorage                fileStorage;
    private final DocumentParser             documentParser;
    private final ChunkingService            chunkingService;
    private final EmbeddingService           embeddingService;
    private final ChunkApplicationService    chunkApplicationService;
    private final DocumentIndexingService    documentIndexingService;
    private final DomainEventPublisher       eventPublisher;
    private final DocumentIngestionWorker    ingestionWorker;
    private final long                       maxFileBytes;

    @Autowired
    public UploadDocumentUseCase(
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher,
            DocumentIngestionWorker ingestionWorker,
            @Value("${app.upload.max-file-bytes:104857600}") long maxFileBytes) {
        this.documentService         = documentService;
        this.fileStorage             = fileStorage;
        this.documentParser          = documentParser;
        this.chunkingService         = chunkingService;
        this.embeddingService        = embeddingService;
        this.chunkApplicationService = chunkApplicationService;
        this.documentIndexingService = documentIndexingService;
        this.eventPublisher          = eventPublisher;
        this.ingestionWorker         = ingestionWorker;
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("app.upload.max-file-bytes must be > 0 but was " + maxFileBytes);
        }
        this.maxFileBytes            = maxFileBytes;
    }

    UploadDocumentUseCase(
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher,
            long maxFileBytes) {
        this(documentService, fileStorage, documentParser, chunkingService, embeddingService,
                chunkApplicationService, documentIndexingService, eventPublisher, null, maxFileBytes);
    }

    UploadDocumentUseCase(
            DocumentApplicationService documentService,
            FileStorage fileStorage,
            DocumentParser documentParser,
            ChunkingService chunkingService,
            EmbeddingService embeddingService,
            ChunkApplicationService chunkApplicationService,
            DocumentIndexingService documentIndexingService,
            DomainEventPublisher eventPublisher) {
        this(documentService, fileStorage, documentParser, chunkingService, embeddingService,
                chunkApplicationService, documentIndexingService, eventPublisher, null, DEFAULT_MAX_FILE_BYTES);
    }

    public Document execute(UploadDocumentCommand cmd) {
        Objects.requireNonNull(cmd,            "command must not be null");
        Objects.requireNonNull(cmd.tenantId(), "tenantId must not be null");
        Objects.requireNonNull(cmd.ownerId(),  "ownerId must not be null");
        Objects.requireNonNull(cmd.metadata(), "metadata must not be null");

        if (cmd.filename() == null || cmd.filename().isBlank()) {
            throw new ApplicationException("filename must not be blank");
        }
        String sanitizedFilename = sanitizeFilename(cmd.filename());
        Objects.requireNonNull(cmd.format(), "format must not be null");

        if (cmd.content() == null) {
            throw new ApplicationException("content must not be null");
        }
        if (cmd.content().length == 0) {
            throw new ApplicationException("content must not be empty");
        }
        if (cmd.content().length > maxFileBytes) {
            throw new ApplicationException(
                    "File size " + cmd.content().length + " bytes exceeds maximum allowed " + maxFileBytes + " bytes");
        }

        SupportedFormat detectedFormat = SupportedFormat.fromFilename(sanitizedFilename).orElse(null);
        if (detectedFormat != null && detectedFormat != cmd.format()) {
            throw new ApplicationException(
                    "Format mismatch: filename '" + sanitizedFilename + "' implies "
                    + detectedFormat + " but " + cmd.format() + " was declared");
        }

        documentParser.detectMimeType(cmd.content())
                .ifPresent(sniffedMime -> validateSniffedMime(sniffedMime, cmd.format()));

        log.debug("Uploading document: filename={} format={} tenant={}",
                sanitizedFilename, cmd.format(), cmd.tenantId());

        // 1. Register — its own short transaction (DocumentApplicationService is @Transactional);
        //    committed and visible immediately, independent of everything that follows
        RegisterDocumentCommand registerCmd = new RegisterDocumentCommand(
                cmd.tenantId(), cmd.ownerId(), sanitizedFilename, cmd.format(), cmd.metadata());
        Document document = documentService.registerDocument(registerCmd);

        if (ingestionWorker != null) {
            try {
                ingestionWorker.ingestAsync(document.getId(), cmd.content(), cmd.format());
                return document;
            } catch (TaskRejectedException ex) {
                log.error("Ingestion executor saturated; marking document FAILED: id={}", document.getId(), ex);
                document.markFailed("Ingestion queue is full; please retry later");
                documentService.updateDocument(document);
                throw new ApplicationException("Ingestion queue is full; please retry later");
            }
        }

        try {
            // 2. Begin parsing
            document.startParsing();

            // 3. Parse with Tika
            ParsedDocument parsed = documentParser.parse(cmd.content(), cmd.format());
            log.debug("Parsed document: id={} status={} chars={}",
                    document.getId(), parsed.status(), parsed.metadata().characterCount());

            // 4. Persist raw file
            String rawPath = rawRelativePath(document);
            fileStorage.store(rawPath, cmd.content());

            // 5. Persist extracted text
            String parsedPath = parsedRelativePath(document);
            fileStorage.store(parsedPath, parsed.extractedText().getBytes(StandardCharsets.UTF_8));

            // 6. Assign storage paths
            document.assignContentPath(rawPath);
            document.assignParsedTextPath(parsedPath);

            // 7. Transition to CHUNKING
            document.startChunking();

            // 8. Chunk the extracted text
            List<Chunk> chunks = chunkingService.chunk(parsed, document.getId(), document.getTenantId());
            log.debug("Chunked document: id={} chunks={}", document.getId(), chunks.size());

            // 9. Transition to EMBEDDING
            document.startEmbedding();

            // 10. Embed chunks — assigns provenance; vectors are returned for single-use indexing
            List<EmbeddedChunk> embeddedChunks = embeddingService.embed(chunks);

            // 11. Persist chunks with embedding provenance — its own short transaction
            //     (ChunkApplicationService is @Transactional); vectors are preserved in the result
            List<EmbeddedChunk> savedEmbeddedChunks = chunkApplicationService.saveAll(embeddedChunks);

            // 12. Index in Weaviate using pre-computed vectors — no second embedding call
            List<Chunk> indexedChunks = documentIndexingService.index(savedEmbeddedChunks);

            // 13. Transition document to INDEXED
            document.markIndexed(indexedChunks.size());

            // 14. Persist final document state — its own short transaction
            document = documentService.updateDocument(document);

            eventPublisher.publish(new DocumentParsedEvent(
                    document.getId(), document.getTenantId(), parsed.detectedFormat(), parsedPath));
            eventPublisher.publish(new DocumentIndexedEvent(
                    document.getId(), document.getTenantId(), indexedChunks.size()));

            log.info("Document fully ingested: id={} filename={} chunks={} status={}",
                    document.getId(), document.getFilename(),
                    indexedChunks.size(), document.getStatus());
            return document;
        } catch (RuntimeException ex) {
            // Steps 2-14 no longer share a transaction with step 1 (ADR HD01), so a failure here
            // would otherwise leave the document silently stuck in whatever PENDING/PARSING/
            // CHUNKING/EMBEDDING status it last reached — indistinguishable from "still in
            // progress." Document.markFailed(String) has existed since the domain model was
            // designed but was never actually called; this is the first caller.
            log.error("Document ingestion failed: id={} filename={} lastStatus={}",
                    document.getId(), document.getFilename(), document.getStatus(), ex);
            document.markFailed(ex.getMessage());
            documentService.updateDocument(document);
            throw ex;
        }
    }

    private String rawRelativePath(Document document) {
        String ext = document.getFormat().name().toLowerCase(Locale.ROOT);
        return document.getTenantId().value() + "/"
             + document.getId().value() + "/raw/"
             + document.getId().value() + "." + ext;
    }

    private String parsedRelativePath(Document document) {
        return document.getTenantId().value() + "/"
             + document.getId().value() + "/parsed.txt";
    }

    static String sanitizeFilename(String rawFilename) {
        // Strip any directory prefix (/ or \)
        int lastSlash = Math.max(rawFilename.lastIndexOf('/'), rawFilename.lastIndexOf('\\'));
        String base = lastSlash >= 0 ? rawFilename.substring(lastSlash + 1) : rawFilename;

        // Remove control characters, null bytes, and Unicode bidi/format characters
        StringBuilder cleaned = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char ch = base.charAt(i);
            if (!Character.isISOControl(ch) && Character.getType(ch) != Character.FORMAT) {
                cleaned.append(ch);
            }
        }
        String sanitized = cleaned.toString().replace("..", "").trim();
        // Strip leading/trailing dots and spaces
        while (sanitized.startsWith(".") || sanitized.startsWith(" ")) {
            sanitized = sanitized.substring(1);
        }
        while (sanitized.endsWith(".") || sanitized.endsWith(" ")) {
            sanitized = sanitized.substring(0, sanitized.length() - 1);
        }
        if (sanitized.isBlank()) {
            throw new ApplicationException("filename must not be blank after sanitization");
        }
        // Collapse double extensions (keep only the final extension)
        int lastDot = sanitized.lastIndexOf('.');
        String stem = lastDot > 0 ? sanitized.substring(0, lastDot).replace('.', '_') : sanitized;
        String ext  = lastDot > 0 ? sanitized.substring(lastDot) : "";
        if (WINDOWS_RESERVED_NAMES.contains(stem.toUpperCase(Locale.ROOT))) {
            stem = "_" + stem;
        }
        return stem + ext;
    }

    private static void validateSniffedMime(String sniffedMime, SupportedFormat declaredFormat) {
        int semicolonIdx = sniffedMime.indexOf(';');
        String baseMime = (semicolonIdx >= 0 ? sniffedMime.substring(0, semicolonIdx) : sniffedMime)
                .trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_SNIFFED_MIMES.contains(baseMime)) {
            throw new ApplicationException("Disallowed file content type detected: " + baseMime);
        }
        if ("application/pdf".equals(baseMime) && declaredFormat != SupportedFormat.PDF) {
            throw new ApplicationException("Content type application/pdf does not match declared format " + declaredFormat);
        }
        if ("application/zip".equals(baseMime)
                && declaredFormat != SupportedFormat.DOCX
                && declaredFormat != SupportedFormat.PPTX
                && declaredFormat != SupportedFormat.XLSX) {
            throw new ApplicationException("Content type application/zip is only permitted for Office Open XML formats");
        }
    }
}
