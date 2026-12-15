package com.mudassirshahzad.eka.infrastructure.event;

import com.mudassirshahzad.eka.application.event.ConversationCreatedEvent;
import com.mudassirshahzad.eka.application.event.DocumentIndexedEvent;
import com.mudassirshahzad.eka.application.event.UserActivatedEvent;
import com.mudassirshahzad.eka.application.shared.AuditService;
import com.mudassirshahzad.eka.domain.shared.DomainEvent;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Listens to application {@link DomainEvent} publications so no published event is a no-op:
 * records Micrometer counters for every domain event and persists compliance audit entries for
 * lifecycle events.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DomainEventAuditListener {

    private final AuditService  auditService;
    private final MeterRegistry meterRegistry;

    @EventListener
    public void onDomainEvent(DomainEvent event) {
        meterRegistry.counter("eka.domain.events", "type", event.getEventType()).increment();
        log.debug("Domain event observed: type={} eventId={}", event.getEventType(), event.getEventId());
    }

    @EventListener
    public void onUserActivated(UserActivatedEvent event) {
        auditService.record(
                event.getTenantId(),
                event.getUserId(),
                "USER_ACTIVATED",
                "USER",
                event.getUserId().value().toString(),
                Map.of("eventId", event.getEventId().toString()));
    }

    @EventListener
    public void onDocumentIndexed(DocumentIndexedEvent event) {
        auditService.record(
                event.getTenantId(),
                null,
                "DOCUMENT_INDEXED",
                "DOCUMENT",
                event.getDocumentId().value().toString(),
                Map.of("chunkCount", event.getChunkCount(), "eventId", event.getEventId().toString()));
    }

    @EventListener
    public void onConversationCreated(ConversationCreatedEvent event) {
        auditService.record(
                event.getTenantId(),
                event.getUserId(),
                "CONVERSATION_CREATED",
                "CONVERSATION",
                event.getConversationId().value().toString(),
                Map.of("eventId", event.getEventId().toString()));
    }
}
