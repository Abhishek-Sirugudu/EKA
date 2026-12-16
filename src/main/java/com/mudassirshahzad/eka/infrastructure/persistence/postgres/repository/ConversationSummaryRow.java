package com.mudassirshahzad.eka.infrastructure.persistence.postgres.repository;

import java.time.Instant;
import java.util.UUID;

public record ConversationSummaryRow(
        UUID    id,
        String  title,
        Instant createdAt,
        Instant updatedAt,
        long    messageCount
) {}
