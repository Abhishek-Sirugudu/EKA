package com.mudassirshahzad.eka.infrastructure.persistence.postgres.adapter;

import com.mudassirshahzad.eka.domain.conversation.Conversation;
import com.mudassirshahzad.eka.domain.conversation.ConversationId;
import com.mudassirshahzad.eka.domain.conversation.ConversationRepository;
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
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class ConversationRepositoryAdapter implements ConversationRepository {

    private final ConversationJpaRepository conversationJpaRepository;
    private final MessageJpaRepository      messageJpaRepository;
    private final UserJpaRepository         userJpaRepository;
    private final TenantJpaRepository       tenantJpaRepository;
    private final ConversationPersistenceMapper mapper;

    @Override
    @Transactional
    public Conversation save(Conversation domain) {
        Optional<ConversationEntity> existing = conversationJpaRepository.findById(domain.getId().value());

        ConversationEntity entity;
        if (existing.isPresent()) {
            entity = existing.get();
            entity.setTitle(domain.getTitle());
            entity.setDeletedAt(domain.getDeletedAt());

            ConversationEntity savedEntity = conversationJpaRepository.save(entity);
            persistNewMessages(domain, savedEntity);
            return domain;
        } else {
            UserEntity   user   = userJpaRepository.getReferenceById(domain.getUserId().value());
            TenantEntity tenant = tenantJpaRepository.getReferenceById(domain.getTenantId().value());
            entity = mapper.toEntity(domain, user, tenant);

            domain.getMessages().forEach(m -> {
                MessageEntity me = mapper.messageToEntity(m, entity);
                entity.getMessages().add(me);
            });
            return mapper.toDomain(conversationJpaRepository.save(entity));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Conversation> findById(ConversationId id) {
        return conversationJpaRepository.findById(id.value()).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Conversation> findByIdAndUserId(ConversationId id, UserId userId) {
        UserEntity user = userJpaRepository.getReferenceById(userId.value());
        return conversationJpaRepository.findByIdAndUser(id.value(), user).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<Conversation> findByUserIdAndTenantId(UserId userId, TenantId tenantId,
                                                              PageRequest pageRequest) {
        UserEntity   user   = userJpaRepository.getReferenceById(userId.value());
        TenantEntity tenant = tenantJpaRepository.getReferenceById(tenantId.value());
        Page<ConversationEntity> page = conversationJpaRepository.findByUserAndTenant(
                user, tenant,
                org.springframework.data.domain.PageRequest.of(pageRequest.pageNumber(), pageRequest.pageSize())
        );
        return PageResult.of(
                page.getContent().stream().map(mapper::toDomain).toList(),
                pageRequest.pageNumber(),
                pageRequest.pageSize(),
                page.getTotalElements()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ConversationSummary> findSummariesByUserIdAndTenantId(
            UserId userId, TenantId tenantId, PageRequest pageRequest) {
        UserEntity   user   = userJpaRepository.getReferenceById(userId.value());
        TenantEntity tenant = tenantJpaRepository.getReferenceById(tenantId.value());
        Page<ConversationSummaryRow> page = conversationJpaRepository.findSummariesByUserAndTenant(
                user, tenant,
                org.springframework.data.domain.PageRequest.of(pageRequest.pageNumber(), pageRequest.pageSize())
        );
        List<ConversationSummary> summaries = page.getContent().stream()
                .map(r -> new ConversationSummary(
                        ConversationId.of(r.id()), r.title(), r.createdAt(), r.updatedAt(), r.messageCount()))
                .toList();
        return PageResult.of(summaries, pageRequest.pageNumber(), pageRequest.pageSize(), page.getTotalElements());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Message> findRecentMessages(ConversationId conversationId, TenantId tenantId, int maxMessages) {
        if (maxMessages <= 0) {
            return List.of();
        }
        Optional<ConversationEntity> conv = conversationJpaRepository.findById(conversationId.value());
        if (conv.isEmpty() || !conv.get().getTenant().getId().equals(tenantId.value())) {
            return List.of();
        }
        List<MessageEntity> desc = messageJpaRepository.findRecentByConversationId(conversationId.value(), maxMessages);
        List<Message> chronological = new ArrayList<>(desc.size());
        for (int i = desc.size() - 1; i >= 0; i--) {
            chronological.add(mapper.messageToDomain(desc.get(i)));
        }
        return Collections.unmodifiableList(chronological);
    }

    @Override
    @Transactional
    public void softDelete(ConversationId id) {
        conversationJpaRepository.softDeleteById(id.value(), Instant.now());
    }

    private void persistNewMessages(Conversation domain, ConversationEntity entity) {
        long persisted = messageJpaRepository.countByConversationId(entity.getId());
        List<Message> domainMessages = domain.getMessages();
        if (persisted >= domainMessages.size()) {
            return;
        }
        List<MessageEntity> toSave = new ArrayList<>();
        for (int i = (int) persisted; i < domainMessages.size(); i++) {
            toSave.add(mapper.messageToEntity(domainMessages.get(i), entity));
        }
        messageJpaRepository.saveAll(toSave);
    }
}
