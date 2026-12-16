package com.mudassirshahzad.eka.api.dto;

import com.mudassirshahzad.eka.domain.conversation.ConversationSummary;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record ConversationSummaryResponse(
        UUID    id,
        String  title,
        Instant createdAt,
        Instant updatedAt,
        long    messageCount
) {
    public ConversationSummaryResponse {
        Objects.requireNonNull(id,        "id must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public static ConversationSummaryResponse from(ConversationSummary summary) {
        return new ConversationSummaryResponse(
                summary.id().value(),
                summary.title(),
                summary.createdAt(),
                summary.updatedAt(),
                summary.messageCount());
    }
}
