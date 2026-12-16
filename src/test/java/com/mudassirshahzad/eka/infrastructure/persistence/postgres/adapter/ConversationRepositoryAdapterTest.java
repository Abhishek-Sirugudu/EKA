package com.mudassirshahzad.eka.infrastructure.persistence.postgres.adapter;

import com.mudassirshahzad.eka.domain.conversation.ConversationId;
import com.mudassirshahzad.eka.domain.conversation.ConversationSummary;
import com.mudassirshahzad.eka.domain.conversation.Message;
import com.mudassirshahzad.eka.domain.shared.PageRequest;
import com.mudassirshahzad.eka.domain.shared.PageResult;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.ConversationEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.MessageEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.TenantEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.entity.UserEntity;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.mapper.ConversationPersistenceMapper;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.ConversationJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.ConversationSummaryRow;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.MessageJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.TenantJpaRepository;
import com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository.UserJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationRepositoryAdapterTest {

    @Mock private ConversationJpaRepository conversationJpaRepository;
    @Mock private MessageJpaRepository      messageJpaRepository;
    @Mock private UserJpaRepository         userJpaRepository;
    @Mock private TenantJpaRepository       tenantJpaRepository;
    @Mock private ConversationPersistenceMapper mapper;

    private ConversationRepositoryAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new ConversationRepositoryAdapter(
                conversationJpaRepository, messageJpaRepository,
                userJpaRepository, tenantJpaRepository, mapper);
    }

    @Test
    void findSummariesByUserIdAndTenantId_issuesSingleProjectionQueryWithoutLoadingMessages() {
        UserId userId = UserId.generate();
        TenantId tenantId = TenantId.generate();
        UserEntity userRef = new UserEntity();
        TenantEntity tenantRef = new TenantEntity();
        UUID convId = UUID.randomUUID();
        Instant now = Instant.now();

        when(userJpaRepository.getReferenceById(userId.value())).thenReturn(userRef);
        when(tenantJpaRepository.getReferenceById(tenantId.value())).thenReturn(tenantRef);
        when(conversationJpaRepository.findSummariesByUserAndTenant(any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(
                        new ConversationSummaryRow(convId, "Chat", now, now, 12L))));

        PageResult<ConversationSummary> page =
                adapter.findSummariesByUserIdAndTenantId(userId, tenantId, PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().getFirst().messageCount()).isEqualTo(12L);
        verify(conversationJpaRepository).findSummariesByUserAndTenant(any(), any(), any());
        verify(conversationJpaRepository, never()).findByUserAndTenant(any(), any(), any());
        verify(messageJpaRepository, never()).findByConversationIdOrderByCreatedAt(any());
    }

    @Test
    void findRecentMessages_loadsOnlyBoundedRecentRowsInChronologicalOrder() {
        ConversationId convId = ConversationId.generate();
        TenantId tenantId = TenantId.generate();
        TenantEntity tenantEntity = new TenantEntity();
        tenantEntity.setId(tenantId.value());
        ConversationEntity convEntity = new ConversationEntity();
        convEntity.setId(convId.value());
        convEntity.setTenant(tenantEntity);

        MessageEntity newerEntity = mock(MessageEntity.class);
        MessageEntity olderEntity = mock(MessageEntity.class);
        Message olderDomain = Message.userMessage("older");
        Message newerDomain = Message.assistantMessage("newer", List.of(), null);

        when(conversationJpaRepository.findById(convId.value())).thenReturn(Optional.of(convEntity));
        when(messageJpaRepository.findRecentByConversationId(convId.value(), 2))
                .thenReturn(List.of(newerEntity, olderEntity));
        when(mapper.messageToDomain(olderEntity)).thenReturn(olderDomain);
        when(mapper.messageToDomain(newerEntity)).thenReturn(newerDomain);

        List<Message> result = adapter.findRecentMessages(convId, tenantId, 2);

        assertThat(result).containsExactly(olderDomain, newerDomain);
        verify(messageJpaRepository).findRecentByConversationId(convId.value(), 2);
        verify(messageJpaRepository, never()).findByConversationIdOrderByCreatedAt(any());
    }
}
