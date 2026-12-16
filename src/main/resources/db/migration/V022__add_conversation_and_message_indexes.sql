-- ============================================================
-- V022: Indexes for paginated conversation summaries and
--       bounded recent-message history queries.
-- ============================================================

CREATE INDEX IF NOT EXISTS idx_conversations_user_tenant_updated
    ON conversations (user_id, tenant_id, updated_at DESC)
    WHERE deleted_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_messages_conversation_created_desc
    ON messages (conversation_id, created_at DESC);
