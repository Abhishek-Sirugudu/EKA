package com.mudassirshahzad.eka.application.shared;

import com.mudassirshahzad.eka.domain.shared.AuditLog;
import com.mudassirshahzad.eka.domain.shared.AuditLogRepository;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AuditServiceTest {

    @Mock private AuditLogRepository auditLogRepository;

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void record_persistsActionWithCorrelationIdFromMdc() {
        AuditService service = new AuditService(auditLogRepository);
        TenantId tenantId = TenantId.generate();
        UserId userId = UserId.generate();
        MDC.put("correlationId", "corr-123");

        service.record(tenantId, userId, "LOGIN_SUCCESS", "AUTH",
                userId.value().toString(), Map.of("method", "password"));

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());

        AuditLog saved = captor.getValue();
        assertThat(saved.tenantId()).isEqualTo(tenantId);
        assertThat(saved.userId()).isEqualTo(userId);
        assertThat(saved.action()).isEqualTo("LOGIN_SUCCESS");
        assertThat(saved.resourceType()).isEqualTo("AUTH");
        assertThat(saved.details()).containsEntry("correlationId", "corr-123");
        assertThat(saved.details()).containsEntry("method", "password");
        assertThat(saved.createdAt()).isNotNull();
    }
}
