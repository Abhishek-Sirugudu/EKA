package com.mudassirshahzad.eka.domain.document;

import java.util.Optional;

public interface DocumentParser {

    ParsedDocument parse(byte[] content, SupportedFormat format);

    /**
     * Sniffs the content's MIME type from magic bytes/content rather than trusting a client-supplied
     * filename or Content-Type header.
     */
    default Optional<String> detectMimeType(byte[] content) {
        return Optional.empty();
    }
}
