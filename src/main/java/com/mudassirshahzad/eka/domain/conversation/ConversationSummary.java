package com.mudassirshahzad.eka.domain.conversation;

import java.time.Instant;
import java.util.Objects;

/**
 * Lightweight projection for paginated conversation listings — carries summary metadata and
 * message count without loading the conversation's messages collection.
 */
public record ConversationSummary(
        ConversationId id,
        String         title,
        Instant        createdAt,
        Instant        updatedAt,
        long           messageCount
) {
    public ConversationSummary {
        Objects.requireNonNull(id,        "id must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
