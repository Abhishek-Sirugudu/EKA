-- ============================================================
-- V021: Add reconciliation_retries to documents and allow
--       DELETING status for recoverable two-phase deletion.
-- ============================================================

ALTER TABLE documents
    ADD COLUMN reconciliation_retries INT NOT NULL DEFAULT 0;

ALTER TABLE documents
    DROP CONSTRAINT IF EXISTS chk_documents_status,
    ADD CONSTRAINT chk_documents_status
        CHECK (status IN ('PENDING','PARSING','CHUNKING','EMBEDDING','INDEXED','FAILED','DELETING'));
