package com.mudassirshahzad.eka.application.document;

import com.mudassirshahzad.eka.application.shared.DomainEventPublisher;
import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.chunk.ChunkMetadata;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.DocumentClassification;
import com.mudassirshahzad.eka.domain.document.DocumentMetadata;
import com.mudassirshahzad.eka.domain.document.DocumentParser;
import com.mudassirshahzad.eka.domain.document.DocumentRepository;
import com.mudassirshahzad.eka.domain.document.DocumentStatus;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import com.mudassirshahzad.eka.domain.document.ParsedDocument;
import com.mudassirshahzad.eka.domain.document.ParsedMetadata;
import com.mudassirshahzad.eka.domain.document.ParsingStatus;
import com.mudassirshahzad.eka.domain.document.SupportedFormat;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentIngestionWorkerTest {

    @Mock private DocumentRepository         documentRepository;
    @Mock private DocumentApplicationService documentService;
    @Mock private FileStorage                fileStorage;
    @Mock private DocumentParser             documentParser;
    @Mock private ChunkingService            chunkingService;
    @Mock private EmbeddingService           embeddingService;
    @Mock private ChunkApplicationService    chunkApplicationService;
    @Mock private DocumentIndexingService    documentIndexingService;
    @Mock private DomainEventPublisher       eventPublisher;

    private DocumentIngestionWorker worker;

    @BeforeEach
    void setUp() {
        worker = new DocumentIngestionWorker(
                documentRepository, documentService, fileStorage, documentParser,
                chunkingService, embeddingService, chunkApplicationService,
                documentIndexingService, eventPublisher);
    }

    @Test
    void ingestAsync_transitionsThroughStagesToIndexed() throws Exception {
        TenantId tenantId = TenantId.generate();
        UserId ownerId = UserId.generate();
        Document doc = Document.create(tenantId, ownerId, "doc.txt", SupportedFormat.TXT,
                DocumentMetadata.builder().classification(DocumentClassification.PUBLIC).build());
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);
        ParsedDocument parsed = new ParsedDocument("hello world",
                new ParsedMetadata("t", null, null, 1, 11),
                SupportedFormat.TXT, ParsingStatus.SUCCESS, Instant.now());
        Chunk chunk = Chunk.create(doc.getId(), tenantId, 0, "hello world", ChunkMetadata.of("sliding-window"));
        EmbeddedChunk embedded = new EmbeddedChunk(chunk, new float[768]);

        when(documentRepository.findById(doc.getId())).thenReturn(Optional.of(doc));
        when(documentService.updateDocument(any())).thenAnswer(inv -> inv.getArgument(0));
        when(documentParser.parse(content, SupportedFormat.TXT)).thenReturn(parsed);
        when(fileStorage.store(anyString(), any(byte[].class))).thenAnswer(inv -> inv.getArgument(0));
        when(chunkingService.chunk(any(), any(), any())).thenReturn(List.of(chunk));
        when(embeddingService.embed(anyList())).thenReturn(List.of(embedded));
        when(chunkApplicationService.saveAll(anyList())).thenReturn(List.of(embedded));
        when(documentIndexingService.index(anyList())).thenReturn(List.of(chunk));

        worker.ingestAsync(doc.getId(), content, SupportedFormat.TXT).get();

        assertThat(doc.getStatus()).isEqualTo(DocumentStatus.INDEXED);
        assertThat(doc.getChunkCount()).isEqualTo(1);
    }

    @Test
    void ingest_marksDocumentFailedWhenPipelineThrows() {
        TenantId tenantId = TenantId.generate();
        UserId ownerId = UserId.generate();
        Document doc = Document.create(tenantId, ownerId, "doc.txt", SupportedFormat.TXT,
                DocumentMetadata.builder().classification(DocumentClassification.PUBLIC).build());
        byte[] content = "hello world".getBytes(StandardCharsets.UTF_8);

        when(documentService.updateDocument(any())).thenAnswer(inv -> inv.getArgument(0));
        when(documentParser.parse(content, SupportedFormat.TXT)).thenThrow(new IllegalStateException("parse boom"));

        Document result = worker.ingest(doc, content, SupportedFormat.TXT);

        assertThat(result.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(result.getIngestionError()).isEqualTo("parse boom");
        verify(documentService, org.mockito.Mockito.atLeast(2)).updateDocument(doc);
    }
}
