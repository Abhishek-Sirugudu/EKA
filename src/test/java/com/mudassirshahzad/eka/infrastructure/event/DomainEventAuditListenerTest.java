package com.mudassirshahzad.eka.infrastructure.event;

import com.mudassirshahzad.eka.application.event.ConversationCreatedEvent;
import com.mudassirshahzad.eka.application.event.DocumentIndexedEvent;
import com.mudassirshahzad.eka.application.event.UserActivatedEvent;
import com.mudassirshahzad.eka.application.shared.AuditService;
import com.mudassirshahzad.eka.domain.conversation.ConversationId;
import com.mudassirshahzad.eka.domain.document.DocumentId;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DomainEventAuditListenerTest {

    @Mock private AuditService auditService;

    private SimpleMeterRegistry      meterRegistry;
    private DomainEventAuditListener listener;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        listener = new DomainEventAuditListener(auditService, meterRegistry);
    }

    @Test
    void onDomainEvent_incrementsMetricCounter() {
        UserActivatedEvent event = new UserActivatedEvent(UserId.generate(), TenantId.generate());

        listener.onDomainEvent(event);

        assertThat(meterRegistry.counter("eka.domain.events", "type", "user.activated").count())
                .isEqualTo(1.0);
    }

    @Test
    void onUserActivated_recordsAuditEntry() {
        TenantId tenantId = TenantId.generate();
        UserId userId = UserId.generate();

        listener.onUserActivated(new UserActivatedEvent(userId, tenantId));

        verify(auditService).record(eq(tenantId), eq(userId), eq("USER_ACTIVATED"),
                eq("USER"), eq(userId.value().toString()), anyMap());
    }

    @Test
    void onDocumentIndexed_recordsAuditEntry() {
        TenantId tenantId = TenantId.generate();
        DocumentId docId = DocumentId.generate();

        listener.onDocumentIndexed(new DocumentIndexedEvent(docId, tenantId, 5));

        verify(auditService).record(eq(tenantId), isNull(), eq("DOCUMENT_INDEXED"),
                eq("DOCUMENT"), eq(docId.value().toString()), anyMap());
    }

    @Test
    void onConversationCreated_recordsAuditEntry() {
        TenantId tenantId = TenantId.generate();
        UserId userId = UserId.generate();
        ConversationId convId = ConversationId.generate();

        listener.onConversationCreated(new ConversationCreatedEvent(convId, userId, tenantId, "Title"));

        verify(auditService).record(eq(tenantId), eq(userId), eq("CONVERSATION_CREATED"),
                eq("CONVERSATION"), eq(convId.value().toString()), anyMap());
    }
}
