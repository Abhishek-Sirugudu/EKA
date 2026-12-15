package com.mudassirshahzad.eka.application.document;

import com.mudassirshahzad.eka.domain.chunk.Chunk;
import com.mudassirshahzad.eka.domain.chunk.ChunkMetadata;
import com.mudassirshahzad.eka.domain.chunk.ChunkRepository;
import com.mudassirshahzad.eka.domain.chunk.VectorStore;
import com.mudassirshahzad.eka.domain.document.Document;
import com.mudassirshahzad.eka.domain.document.DocumentClassification;
import com.mudassirshahzad.eka.domain.document.DocumentId;
import com.mudassirshahzad.eka.domain.document.DocumentMetadata;
import com.mudassirshahzad.eka.domain.document.FileStorage;
import com.mudassirshahzad.eka.domain.document.SupportedFormat;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import com.mudassirshahzad.eka.domain.user.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeleteDocumentUseCaseTest {

    @Mock private DocumentApplicationService documentService;
    @Mock private ChunkRepository            chunkRepository;
    @Mock private VectorStore                vectorStore;
    @InjectMocks private DeleteDocumentUseCase useCase;

    private final TenantId      tenantId   = TenantId.generate();
    private final DocumentId    documentId = DocumentId.generate();
    private final UserId        deletedBy  = UserId.generate();
    private final Set<UserRole> roles      = Set.of(UserRole.USER);

    private DeleteDocumentCommand cmd() {
        return new DeleteDocumentCommand(documentId, tenantId, deletedBy, roles);
    }

    private Chunk indexedChunk(String vectorId) {
        Chunk c = Chunk.create(documentId, tenantId, 0, "text", ChunkMetadata.of("sliding-window"));
        c.assignVectorId(vectorId);
        return c;
    }

    @Test
    void execute_rejectsNullCommand() {
        assertThatNullPointerException().isThrownBy(() -> useCase.execute(null));
    }

    @Test
    void execute_rejectsNullDocumentId() {
        var cmd = new DeleteDocumentCommand(null, tenantId, deletedBy, roles);
        assertThatNullPointerException().isThrownBy(() -> useCase.execute(cmd));
    }

    @Test
    void execute_rejectsNullTenantId() {
        var cmd = new DeleteDocumentCommand(documentId, null, deletedBy, roles);
        assertThatNullPointerException().isThrownBy(() -> useCase.execute(cmd));
    }

    @Test
    void execute_rejectsNullDeletedBy() {
        var cmd = new DeleteDocumentCommand(documentId, tenantId, null, roles);
        assertThatNullPointerException().isThrownBy(() -> useCase.execute(cmd));
    }

    @Test
    void execute_deletesVectorsAndChunksBeforeDocument() {
        when(chunkRepository.findByDocumentId(documentId))
                .thenReturn(List.of(indexedChunk("vector-1"), indexedChunk("vector-2")));

        useCase.execute(cmd());

        verify(vectorStore).deleteByIds(List.of("vector-1", "vector-2"));
        verify(chunkRepository).deleteByDocumentId(documentId);
        verify(documentService).deleteDocument(cmd());
    }

    @Test
    void execute_skipsVectorDeletion_whenNoIndexedChunks() {
        when(chunkRepository.findByDocumentId(documentId)).thenReturn(List.of());

        useCase.execute(cmd());

        verify(vectorStore, never()).deleteByIds(anyList());
        verify(chunkRepository).deleteByDocumentId(documentId);
        verify(documentService).deleteDocument(cmd());
    }

    @Test
    void execute_deletesVectorsFilesChunksAndDocumentInOrder() {
        FileStorage fileStorage = mock(FileStorage.class);
        DeleteDocumentUseCase fullUseCase = new DeleteDocumentUseCase(
                documentService, chunkRepository, vectorStore, fileStorage);

        Document doc = Document.create(tenantId, deletedBy, "doc.txt", SupportedFormat.TXT,
                DocumentMetadata.builder().classification(DocumentClassification.PUBLIC).build());
        doc.assignContentPath("t/d/raw/d.txt");
        doc.assignParsedTextPath("t/d/parsed.txt");
        DeleteDocumentCommand command = cmd();

        when(documentService.markDeleting(command)).thenReturn(doc);
        when(chunkRepository.findByDocumentId(documentId)).thenReturn(List.of(indexedChunk("v-1")));

        fullUseCase.execute(command);

        InOrder order = inOrder(documentService, vectorStore, fileStorage, chunkRepository);
        order.verify(documentService).markDeleting(command);
        order.verify(vectorStore).deleteByIds(List.of("v-1"));
        order.verify(fileStorage).delete("t/d/raw/d.txt");
        order.verify(fileStorage).delete("t/d/parsed.txt");
        order.verify(chunkRepository).deleteByDocumentId(documentId);
        order.verify(documentService).deleteDocument(command);
    }

    @Test
    void execute_whenVectorDeletionFails_doesNotDeleteFilesChunksOrDocument() {
        FileStorage fileStorage = mock(FileStorage.class);
        DeleteDocumentUseCase fullUseCase = new DeleteDocumentUseCase(
                documentService, chunkRepository, vectorStore, fileStorage);
        DeleteDocumentCommand command = cmd();

        Document doc = Document.create(tenantId, deletedBy, "doc.txt", SupportedFormat.TXT,
                DocumentMetadata.builder().classification(DocumentClassification.PUBLIC).build());
        doc.assignContentPath("t/d/raw/d.txt");

        when(documentService.markDeleting(command)).thenReturn(doc);
        when(chunkRepository.findByDocumentId(documentId)).thenReturn(List.of(indexedChunk("v-1")));
        doThrow(new RuntimeException("weaviate down")).when(vectorStore).deleteByIds(anyList());

        assertThatThrownBy(() -> fullUseCase.execute(command))
                .isInstanceOf(RuntimeException.class);

        verify(fileStorage, never()).delete(any());
        verify(chunkRepository, never()).deleteByDocumentId(any());
        verify(documentService, never()).deleteDocument(any());
    }
}
