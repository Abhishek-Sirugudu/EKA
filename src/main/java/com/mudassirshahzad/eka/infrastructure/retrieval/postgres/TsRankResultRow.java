package com.mudassirshahzad.eka.infrastructure.retrieval.postgres;

import java.util.UUID;

/**
 * Infrastructure-only DTO for a single row returned by the PostgreSQL FTS query.
 * Never crosses the infrastructure boundary â€” it is converted to {@code RetrievedChunk}
 * inside {@link PostgresTsRankRetrievalAdapter} after score normalization.
 */
record TsRankResultRow(UUID chunkId, UUID documentId, UUID tenantId, String content, double rawScore) {}
