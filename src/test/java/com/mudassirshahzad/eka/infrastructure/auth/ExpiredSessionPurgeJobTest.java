package com.mudassirshahzad.eka.infrastructure.auth;

import com.mudassirshahzad.eka.application.auth.SessionApplicationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExpiredSessionPurgeJobTest {

    @Mock
    private SessionApplicationService sessionApplicationService;

    @Test
    void purgeExpiredSessionsDelegatesToApplicationService() {
        when(sessionApplicationService.purgeExpiredSessions()).thenReturn(4);
        ExpiredSessionPurgeJob job = new ExpiredSessionPurgeJob(sessionApplicationService);

        job.purgeExpiredSessions();

        verify(sessionApplicationService).purgeExpiredSessions();
    }

    @Test
    void purgeExpiredSessionsSwallowsRuntimeExceptions() {
        when(sessionApplicationService.purgeExpiredSessions()).thenThrow(new RuntimeException("db timeout"));
        ExpiredSessionPurgeJob job = new ExpiredSessionPurgeJob(sessionApplicationService);

        job.purgeExpiredSessions();

        verify(sessionApplicationService).purgeExpiredSessions();
    }
}
