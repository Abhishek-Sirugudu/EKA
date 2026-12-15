package com.mudassirshahzad.eka.domain.document;

public enum DocumentStatus {
    PENDING,
    PARSING,
    CHUNKING,
    EMBEDDING,
    INDEXED,
    FAILED,
    DELETING;

    public boolean isTerminal() {
        return this == INDEXED || this == FAILED || this == DELETING;
    }

    public boolean isProcessing() {
        return this == PARSING || this == CHUNKING || this == EMBEDDING;
    }
}
