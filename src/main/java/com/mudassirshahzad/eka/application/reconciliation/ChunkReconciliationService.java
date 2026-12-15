package com.mudassirshahzad.eka.application.reconciliation;

import com.mudassirshahzad.eka.application.document.DocumentIndexingService;
import com.mudassirshahzad.eka.application.document.EmbeddedChunk;
import com.mudassirshahzad.eka.application.document.EmbeddingService;
import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.chunk.ChunkRepository;
import com.mudassirshahzad.eka.domain.chunk.VectorStore;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.DocumentId;
import com.mudassirshahzad.eka.domain.document.DocumentRepository;
import com.mudassirshahzad.eka.domain.document.DocumentStatus;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Detects and repairs Postgres↔Weaviate drift (WP-3, ADR OR02).
 *
 * <h3>What drift this finds</h3>
 * <p>Chunks committed to Postgres whose vectors never reached Weaviate. A chunk is assigned its
 * {@code vectorId} only after {@code VectorStore.index} succeeds, so a committed row with a null
 * {@code vectorId} is precisely the residue of a partial write. That state became reachable when
 * ADR HD01 split the upload pipeline's single long transaction into short per-step ones — the
 * correct fix for holding a database connection across a Weaviate call, but one that makes
 * "Postgres committed, Weaviate did not" a real outcome rather than an impossible one.
 *
 * <h3>Repair reuses the ingestion path rather than reimplementing it</h3>
 * <p>Repair is {@code EmbeddingService.embed} followed by {@code DocumentIndexingService.index} —
 * the same two collaborators a first-time ingestion uses, unchanged. {@code DocumentIndexingService}
 * is already idempotent (it clears any stale vector before re-indexing), so re-running it against a
 * chunk that was in fact indexed is harmless. Writing a second, reconciliation-specific indexing
 * path would create exactly the drift-between-two-implementations this service exists to detect.
 *
 * <h3>Deliberately not covered: Weaviate-side orphans</h3>
 * <p>The reverse direction — a vector in Weaviate with no surviving Postgres chunk — is not
 * detected here. Doing it properly needs a full-collection enumeration that {@code VectorStore}
 * does not expose, and the exposure is low: the delete path runs vector deletion first and is
 * naturally idempotent (ADR HD07), so a crash mid-delete leaves at worst an unreferenced vector
 * that no query can return, since every retrieval result is resolved back through Postgres.
 * Recorded as a bounded, deliberate limitation rather than left as an unstated gap.
 */
@Slf4j
@Service
public class ChunkReconciliationService {

    private static final long DEFAULT_GRACE_PERIOD_SECONDS = 0L;
    private static final int  DEFAULT_MAX_RETRIES          = 3;

    private final ChunkRepository         chunkRepository;
    private final EmbeddingService        embeddingService;
    private final DocumentIndexingService indexingService;
    private final MeterRegistry           meterRegistry;
    private final DocumentRepository      documentRepository;
    private final VectorStore             vectorStore;
    private final FileStorage             fileStorage;
    private final int                     batchSize;
    private final long                    gracePeriodSeconds;
    private final int                     maxRetries;

    public ChunkReconciliationService(
            ChunkRepository chunkRepository,
            EmbeddingService embeddingService,
            DocumentIndexingService indexingService,
            MeterRegistry meterRegistry,
            int batchSize
    ) {
        this(chunkRepository, embeddingService, indexingService, meterRegistry,
                null, null, null, batchSize, DEFAULT_GRACE_PERIOD_SECONDS, DEFAULT_MAX_RETRIES);
    }

    public ChunkReconciliationService(
            ChunkRepository chunkRepository,
            EmbeddingService embeddingService,
            DocumentIndexingService indexingService,
            MeterRegistry meterRegistry,
            DocumentRepository documentRepository,
            VectorStore vectorStore,
            int batchSize,
            long gracePeriodSeconds,
            int maxRetries
    ) {
        this(chunkRepository, embeddingService, indexingService, meterRegistry,
                documentRepository, vectorStore, null, batchSize, gracePeriodSeconds, maxRetries);
    }

    @Autowired
    public ChunkReconciliationService(
            ChunkRepository chunkRepository,
            EmbeddingService embeddingService,
            DocumentIndexingService indexingService,
            MeterRegistry meterRegistry,
            DocumentRepository documentRepository,
            VectorStore vectorStore,
            FileStorage fileStorage,
            @Value("${app.reconciliation.batch-size:100}") int batchSize,
            @Value("${app.reconciliation.grace-period-seconds:60}") long gracePeriodSeconds,
            @Value("${app.reconciliation.max-retries:3}") int maxRetries
    ) {
        this.chunkRepository    = Objects.requireNonNull(chunkRepository, "chunkRepository");
        this.embeddingService   = Objects.requireNonNull(embeddingService, "embeddingService");
        this.indexingService    = Objects.requireNonNull(indexingService, "indexingService");
        this.meterRegistry      = Objects.requireNonNull(meterRegistry, "meterRegistry");
        this.documentRepository = documentRepository;
        this.vectorStore        = vectorStore;
        this.fileStorage        = fileStorage;
        if (batchSize <= 0) {
            throw new IllegalStateException(
                    "app.reconciliation.batch-size must be positive, but was " + batchSize);
        }
        if (gracePeriodSeconds < 0) {
            throw new IllegalStateException(
                    "app.reconciliation.grace-period-seconds must be >= 0, but was " + gracePeriodSeconds);
        }
        if (maxRetries <= 0) {
            throw new IllegalStateException(
                    "app.reconciliation.max-retries must be positive, but was " + maxRetries);
        }
        this.batchSize          = batchSize;
        this.gracePeriodSeconds = gracePeriodSeconds;
        this.maxRetries         = maxRetries;
    }

    /**
     * Runs one bounded reconciliation pass.
     *
     * <p>Deliberately not {@code @Transactional}: repair calls Ollama (embedding) and Weaviate
     * (indexing), and holding a pooled database connection across those is the exact anti-pattern
     * ADR HD01/HD07 removed from the ingestion and delete paths. The collaborators keep their own
     * short transactions.
     */
    public ReconciliationResult reconcile() {
        completeInterruptedDeletions();
        List<Chunk> unindexed = gracePeriodSeconds > 0
                ? chunkRepository.findUnindexed(batchSize, Instant.now().minusSeconds(gracePeriodSeconds))
                : chunkRepository.findUnindexed(batchSize);
        if (unindexed.isEmpty()) {
            return ReconciliationResult.nothingToDo();
        }

        log.warn("Reconciliation detected {} chunk(s) present in Postgres but not indexed in Weaviate",
                unindexed.size());
        meterRegistry.counter("eka.reconciliation.drift.detected").increment(unindexed.size());

        int repaired = 0;
        int failed   = 0;
        Set<DocumentId> repairedDocs = new HashSet<>();
        Set<DocumentId> failedDocs   = new HashSet<>();

        // One chunk at a time: a single un-embeddable chunk must not prevent every other chunk in
        // the batch from being repaired. Throughput is not the constraint here — a reconciliation
        // pass is rare, and correctness of the surviving repairs matters more.
        for (Chunk chunk : unindexed) {
            try {
                if (vectorStore != null && chunk.getVectorId() != null) {
                    vectorStore.deleteByIds(List.of(chunk.getVectorId()));
                }
                List<EmbeddedChunk> embedded = embeddingService.embed(List.of(chunk));
                indexingService.index(embedded);
                repaired++;
                repairedDocs.add(chunk.getDocumentId());
            } catch (RuntimeException ex) {
                failed++;
                failedDocs.add(chunk.getDocumentId());
                // Chunk content is never logged (Security/Logging Policy); the id is enough to act on.
                log.warn("Reconciliation could not repair chunk {}: {}",
                        chunk.getId(), ex.getClass().getSimpleName());
            }
        }

        updateDocumentStatuses(repairedDocs, failedDocs);

        meterRegistry.counter("eka.reconciliation.repaired").increment(repaired);
        if (failed > 0) {
            meterRegistry.counter("eka.reconciliation.failed").increment(failed);
            log.error("Reconciliation left {} chunk(s) unrepaired — a dependency is likely unavailable", failed);
        }

        log.info("Reconciliation pass complete: detected={} repaired={} failed={}",
                unindexed.size(), repaired, failed);
        return new ReconciliationResult(unindexed.size(), repaired, failed);
    }

    private void updateDocumentStatuses(Set<DocumentId> repairedDocs, Set<DocumentId> failedDocs) {
        if (documentRepository == null) {
            return;
        }
        for (DocumentId docId : failedDocs) {
            documentRepository.findById(docId).ifPresent(doc -> {
                if (doc.getStatus() == DocumentStatus.DELETING || doc.getStatus() == DocumentStatus.FAILED) {
                    return;
                }
                int retries = doc.incrementReconciliationRetries();
                if (retries >= maxRetries) {
                    doc.markFailed("Reconciliation failed after " + retries + " attempts");
                }
                documentRepository.save(doc);
            });
        }
        for (DocumentId docId : repairedDocs) {
            if (failedDocs.contains(docId)) {
                continue;
            }
            documentRepository.findById(docId).ifPresent(doc -> {
                if (doc.getStatus() == DocumentStatus.DELETING || doc.getStatus() == DocumentStatus.FAILED) {
                    return;
                }
                List<Chunk> docChunks = chunkRepository.findByDocumentId(docId);
                boolean allIndexed = !docChunks.isEmpty()
                        && docChunks.stream().allMatch(c -> c.getVectorId() != null);
                if (allIndexed && doc.getStatus() != DocumentStatus.INDEXED) {
                    doc.markIndexedFromReconciliation(docChunks.size());
                    documentRepository.save(doc);
                }
            });
        }
    }

    private void completeInterruptedDeletions() {
        if (documentRepository == null) {
            return;
        }
        List<Document> deleting = documentRepository.findByStatus(DocumentStatus.DELETING, batchSize);
        for (Document doc : deleting) {
            try {
                List<Chunk> chunks = chunkRepository.findByDocumentId(doc.getId());
                List<String> vectorIds = chunks.stream()
                        .filter(c -> c.getVectorId() != null)
                        .map(Chunk::getVectorId)
                        .toList();
                if (vectorStore != null && !vectorIds.isEmpty()) {
                    vectorStore.deleteByIds(vectorIds);
                }
                if (fileStorage != null) {
                    if (doc.getRawContentPath() != null && !doc.getRawContentPath().isBlank()) {
                        fileStorage.delete(doc.getRawContentPath());
                    }
                    if (doc.getParsedTextPath() != null && !doc.getParsedTextPath().isBlank()) {
                        fileStorage.delete(doc.getParsedTextPath());
                    }
                }
                chunkRepository.deleteByDocumentId(doc.getId());
                documentRepository.softDelete(doc.getId());
                log.info("Reconciliation completed interrupted deletion for document {}", doc.getId());
            } catch (RuntimeException ex) {
                log.warn("Reconciliation could not finish deleting document {}: {}",
                        doc.getId(), ex.getClass().getSimpleName());
            }
        }
    }
}
