package com.mudassirshahzad.eka.evaluation;

import com.mudassirshahzad.eka.domain.chunk.ChunkId;
import com.mudassirshahzad.eka.domain.document.DocumentId;
import com.mudassirshahzad.eka.domain.query.MetadataFilter;
import com.mudassirshahzad.eka.domain.retrieval.model.RetrievalOptions;
import com.mudassirshahzad.eka.domain.retrieval.model.RetrievalResult;
import com.mudassirshahzad.eka.domain.retrieval.model.RetrievedChunk;
import com.mudassirshahzad.eka.domain.retrieval.model.SearchMetadata;
import com.mudassirshahzad.eka.domain.retrieval.port.RetrievalPort;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.infrastructure.ranking.RrfRankingAdapter;
import com.mudassirshahzad.eka.infrastructure.retrieval.hybrid.HybridRetrievalAdapter;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Re-runnable fixed-corpus retrieval evaluation test verifying hybrid lexical + semantic fusion
 * produces expected top documents for known queries.
 */
class RetrievalEvaluationTest {

    private static final TenantId TENANT = TenantId.generate();

    private record CorpusDoc(DocumentId docId, ChunkId chunkId, String text, double semanticScore) {}

    @Test
    void fixedCorpus_hybridRrfRetrieval_ranksExpectedTopDocuments() {
        DocumentId docAuth    = DocumentId.generate();
        DocumentId docBilling = DocumentId.generate();
        DocumentId docRag     = DocumentId.generate();

        List<CorpusDoc> corpus = List.of(
                new CorpusDoc(docAuth,    ChunkId.generate(), "JWT authentication and session revocation on user deactivation", 0.92),
                new CorpusDoc(docBilling, ChunkId.generate(), "Invoice billing cycle and refund policy within 30 days",        0.40),
                new CorpusDoc(docRag,     ChunkId.generate(), "Hybrid retrieval fuses vector search and full text ts_rank",     0.85)
        );

        RetrievalPort vectorPort = (query, tenantId, filter, options) -> {
            List<RetrievedChunk> hits = corpus.stream()
                    .sorted(Comparator.comparingDouble(CorpusDoc::semanticScore).reversed())
                    .limit(options.topK())
                    .map(d -> new RetrievedChunk(d.chunkId(), d.docId(), tenantId, d.text(), d.semanticScore(), 0))
                    .toList();
            return new RetrievalResult(reindex(hits), new SearchMetadata(hits.size(), 1L, "vector"), query);
        };

        RetrievalPort tsRankPort = (query, tenantId, filter, options) -> {
            String q = query.toLowerCase(Locale.ROOT);
            List<RetrievedChunk> hits = corpus.stream()
                    .filter(d -> {
                        for (String term : q.split("\\s+")) {
                            if (d.text().toLowerCase(Locale.ROOT).contains(term)) return true;
                        }
                        return false;
                    })
                    .map(d -> new RetrievedChunk(d.chunkId(), d.docId(), tenantId, d.text(), 1.0, 0))
                    .toList();
            return new RetrievalResult(reindex(hits), new SearchMetadata(hits.size(), 1L, "ts_rank"), query);
        };

        HybridRetrievalAdapter hybrid = new HybridRetrievalAdapter(vectorPort, tsRankPort);
        RrfRankingAdapter rrf = new RrfRankingAdapter(60);

        RetrievalResult fusedAuth = hybrid.retrieve("session revocation", TENANT, MetadataFilter.NONE, RetrievalOptions.of(5));
        List<RetrievedChunk> rankedAuth = rrf.rank(fusedAuth.items(), "session revocation");
        assertThat(rankedAuth.getFirst().documentId()).isEqualTo(docAuth);

        RetrievalResult fusedRag = hybrid.retrieve("ts_rank fusion", TENANT, MetadataFilter.NONE, RetrievalOptions.of(5));
        List<RetrievedChunk> rankedRag = rrf.rank(fusedRag.items(), "ts_rank fusion");
        assertThat(rankedRag).extracting(RetrievedChunk::documentId).contains(docRag);
    }

    private static List<RetrievedChunk> reindex(List<RetrievedChunk> items) {
        java.util.List<RetrievedChunk> out = new java.util.ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            RetrievedChunk c = items.get(i);
            out.add(new RetrievedChunk(c.chunkId(), c.documentId(), c.tenantId(), c.content(), c.score(), i));
        }
        return out;
    }
}
