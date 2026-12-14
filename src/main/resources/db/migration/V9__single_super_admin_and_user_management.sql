-- ============================================================================
-- V9__single_super_admin_and_user_management.sql
-- Enforce single super admin (ADMIN) and support user lifecycle / restrictions
-- ============================================================================

-- 1. Enforce at most one super admin row at the database level
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_single_super_admin
    ON users (role) WHERE role = 'ADMIN';

-- 2. User optimistic locking, immediate token invalidation, restriction, suspension, login tracking & anonymization
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS token_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS posting_restricted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS restriction_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS restricted_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS suspension_reason VARCHAR(500),
    ADD COLUMN IF NOT EXISTS suspended_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS last_login_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS anonymized_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX IF NOT EXISTS idx_users_role_status ON users (role, is_active, posting_restricted);
CREATE INDEX IF NOT EXISTS idx_users_created_at ON users (created_at DESC);

-- 3. Explicit reason column on immutable admin audit logs
ALTER TABLE admin_audit_logs
    ADD COLUMN IF NOT EXISTS reason VARCHAR(500);
