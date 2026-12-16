package com.mudassirshahzad.eka.infrastructure.reconciliation;

import com.mudassirshahzad.eka.application.reconciliation.ChunkReconciliationService;
import com.mudassirshahzad.eka.application.reconciliation.ReconciliationResult;
import com.mudassirshahzad.eka.domain.shared.ReconciliationLock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationJobTest {

    @Mock
    private ChunkReconciliationService reconciliationService;

    @Mock
    private ReconciliationLock reconciliationLock;

    @Test
    void runSkipsReconciliationWhenLockIsNotAcquired() {
        when(reconciliationLock.tryLock()).thenReturn(false);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReconciliationJob job = new ReconciliationJob(reconciliationService, registry, reconciliationLock);

        job.run();

        verify(reconciliationService, never()).reconcile();
        verify(reconciliationLock, never()).unlock();
    }

    @Test
    void runExecutesReconciliationAndUnlocksOnSuccess() {
        when(reconciliationLock.tryLock()).thenReturn(true);
        when(reconciliationService.reconcile()).thenReturn(ReconciliationResult.nothingToDo());
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReconciliationJob job = new ReconciliationJob(reconciliationService, registry, reconciliationLock);

        job.run();

        verify(reconciliationService).reconcile();
        verify(reconciliationLock).unlock();
        assertThat(registry.get("eka.reconciliation.seconds_since_last_success").gauge().value())
                .isGreaterThanOrEqualTo(0.0);
    }

    @Test
    void runSwallowsExceptionsAndStillReleasesLock() {
        when(reconciliationLock.tryLock()).thenReturn(true);
        when(reconciliationService.reconcile()).thenThrow(new IllegalStateException("weaviate down"));
        doThrow(new RuntimeException("unlock failed")).when(reconciliationLock).unlock();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReconciliationJob job = new ReconciliationJob(reconciliationService, registry, reconciliationLock);

        job.run();

        verify(reconciliationService).reconcile();
        verify(reconciliationLock).unlock();
    }
}
