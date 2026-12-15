-- ============================================================
-- V020: Normalize existing user emails and enforce case-insensitive
--       uniqueness per tenant.
-- ============================================================

UPDATE users
SET email = lower(btrim(email))
WHERE email <> lower(btrim(email));

CREATE UNIQUE INDEX uq_users_tenant_normalized_email
    ON users (tenant_id, lower(btrim(email)));
