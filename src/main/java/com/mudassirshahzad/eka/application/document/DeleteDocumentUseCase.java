package com.mudassirshahzad.eka.application.document;

import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.chunk.ChunkRepository;
import com.mudassirshahzad.eka.domain.chunk.VectorStore;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * Deliberately <b>not</b> {@code @Transactional} at the class level (v0.7.2, ADR HD07 — mirrors
 * {@link UploadDocumentUseCase}'s ADR HD01). Marks the document {@code DELETING} first, then
 * deletes vectors from Weaviate, raw/parsed files from {@link FileStorage}, chunk rows from
 * PostgreSQL, and finally soft-deletes the document row. If a partial failure interrupts deletion
 * after {@code DELETING} is persisted, reconciliation completes the cleanup idempotently.
 */
@Slf4j
@Service
public class DeleteDocumentUseCase {

    private final DocumentApplicationService documentService;
    private final ChunkRepository            chunkRepository;
    private final VectorStore                vectorStore;
    private final FileStorage                fileStorage;

    @Autowired
    public DeleteDocumentUseCase(
            DocumentApplicationService documentService,
            ChunkRepository chunkRepository,
            VectorStore vectorStore,
            FileStorage fileStorage) {
        this.documentService = documentService;
        this.chunkRepository = chunkRepository;
        this.vectorStore     = vectorStore;
        this.fileStorage     = fileStorage;
    }

    DeleteDocumentUseCase(
            DocumentApplicationService documentService,
            ChunkRepository chunkRepository,
            VectorStore vectorStore) {
        this(documentService, chunkRepository, vectorStore, null);
    }

    public void execute(DeleteDocumentCommand cmd) {
        Objects.requireNonNull(cmd,            "command must not be null");
        Objects.requireNonNull(cmd.documentId(), "documentId must not be null");
        Objects.requireNonNull(cmd.tenantId(),   "tenantId must not be null");
        Objects.requireNonNull(cmd.deletedBy(),  "deletedBy must not be null");

        log.debug("Deleting document: id={} tenant={} by={}",
                cmd.documentId(), cmd.tenantId(), cmd.deletedBy());

        // 1. Mark DELETING so interrupted deletions can be resumed by reconciliation
        Document document = documentService.markDeleting(cmd);

        // 2. Remove vectors from Weaviate before touching DB chunks
        List<Chunk> chunks = chunkRepository.findByDocumentId(cmd.documentId());
        List<String> vectorIds = chunks.stream()
                .filter(c -> c.getVectorId() != null)
                .map(Chunk::getVectorId)
                .toList();
        if (!vectorIds.isEmpty()) {
            vectorStore.deleteByIds(vectorIds);
            log.debug("Removed {} vector(s) from Weaviate for document {}", vectorIds.size(), cmd.documentId());
        }

        // 3. Remove stored raw and parsed files
        if (fileStorage != null && document != null) {
            deleteIfPresent(document.getRawContentPath());
            deleteIfPresent(document.getParsedTextPath());
        }

        // 4. Remove chunks from PostgreSQL
        chunkRepository.deleteByDocumentId(cmd.documentId());

        // 5. Soft-delete document + publish DocumentDeletedEvent
        documentService.deleteDocument(cmd);
    }

    private void deleteIfPresent(String path) {
        if (path != null && !path.isBlank()) {
            fileStorage.delete(path);
        }
    }
}
