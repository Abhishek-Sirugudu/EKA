package com.mudassirshahzad.eka.domain.conversation;

import com.mudassirshahzad.eka.domain.shared.PageRequest;
import com.mudassirshahzad.eka.domain.shared.PageResult;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import com.mudassirshahzad.eka.domain.user.UserId;

import java.util.List;
import java.util.Optional;

public interface ConversationRepository {

    Conversation save(Conversation conversation);

    Optional<Conversation> findById(ConversationId id);

    Optional<Conversation> findByIdAndUserId(ConversationId id, UserId userId);

    PageResult<Conversation> findByUserIdAndTenantId(UserId userId, TenantId tenantId, PageRequest pageRequest);

    default PageResult<ConversationSummary> findSummariesByUserIdAndTenantId(
            UserId userId, TenantId tenantId, PageRequest pageRequest) {
        PageResult<Conversation> page = findByUserIdAndTenantId(userId, tenantId, pageRequest);
        List<ConversationSummary> summaries = page.content().stream()
                .map(c -> new ConversationSummary(
                        c.getId(), c.getTitle(), c.getCreatedAt(), c.getUpdatedAt(), c.getMessages().size()))
                .toList();
        return PageResult.of(summaries, page.pageNumber(), page.pageSize(), page.totalElements());
    }

    default List<Message> findRecentMessages(ConversationId conversationId, TenantId tenantId, int maxMessages) {
        if (maxMessages <= 0) {
            return List.of();
        }
        return findById(conversationId)
                .filter(c -> c.getTenantId().equals(tenantId))
                .map(c -> c.recentMessages(maxMessages))
                .orElse(List.of());
    }

    void softDelete(ConversationId id);
}
