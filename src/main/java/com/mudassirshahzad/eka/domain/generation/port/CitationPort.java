package com.mudassirshahzad.eka.domain.generation.port;

import com.mudassirshahzad.eka.domain.conversation.Citation;
import com.mudassirshahzad.eka.domain.retrieval.model.AssembledContext;
import com.mudassirshahzad.eka.domain.shared.TenantId;

import java.util.List;

public interface CitationPort {

    List<Citation> resolve(String generatedText, AssembledContext context, TenantId tenantId);

    /**
     * Strips citation markers (e.g. {@code [SOURCE:99]}) that reference nonexistent chunks in
     * {@code context}, while leaving valid markers intact.
     */
    default String sanitizeMarkers(String generatedText, AssembledContext context) {
        return generatedText;
    }
}
