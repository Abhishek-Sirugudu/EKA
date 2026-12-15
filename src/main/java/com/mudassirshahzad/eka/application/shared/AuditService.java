package com.mudassirshahzad.eka.application.shared;

import com.mudassirshahzad.eka.domain.shared.AuditLog;
import com.mudassirshahzad.eka.domain.shared.AuditLogRepository;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Persists immutable security and lifecycle audit entries to {@link AuditLogRepository}.
 *
 * <p>Uses {@link Propagation#REQUIRES_NEW} so audit records (such as failed login attempts) are
 * committed even when the calling use case is {@code readOnly = true} or throws an exception that
 * rolls back its outer transaction. Never stores secrets or raw credentials.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {

    private static final String CORRELATION_ID_MDC_KEY = "correlationId";

    private final AuditLogRepository auditLogRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            TenantId tenantId,
            UserId userId,
            String action,
            String resourceType,
            String resourceId,
            Map<String, Object> details,
            InetAddress ipAddress) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(resourceType, "resourceType must not be null");

        Map<String, Object> enriched = new LinkedHashMap<>();
        if (details != null) {
            enriched.putAll(details);
        }
        String correlationId = MDC.get(CORRELATION_ID_MDC_KEY);
        if (correlationId != null && !correlationId.isBlank()) {
            enriched.putIfAbsent("correlationId", correlationId);
        }

        AuditLog entry = AuditLog.of(
                tenantId,
                userId,
                action,
                resourceType,
                resourceId,
                Collections.unmodifiableMap(enriched),
                ipAddress);
        auditLogRepository.save(entry);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            TenantId tenantId,
            UserId userId,
            String action,
            String resourceType,
            String resourceId,
            Map<String, Object> details) {
        record(tenantId, userId, action, resourceType, resourceId, details, null);
    }
}
