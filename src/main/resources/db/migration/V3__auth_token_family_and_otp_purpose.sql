-- ============================================================================
-- V3__auth_token_family_and_otp_purpose.sql
-- Phase 2 Auth Enhancements:
--   1. Allow citizen signup with email OR mobile (at least one required)
--   2. Refresh token family tracking for token rotation & reuse detection
--   3. OTP purpose tracking (SIGNUP vs PASSWORD_RESET)
-- ============================================================================

ALTER TABLE users
    ALTER COLUMN email DROP NOT NULL,
    ALTER COLUMN mobile DROP NOT NULL;

ALTER TABLE users
    ADD CONSTRAINT chk_users_email_or_mobile CHECK (email IS NOT NULL OR mobile IS NOT NULL);

ALTER TABLE refresh_tokens
    ADD COLUMN family_id UUID NOT NULL DEFAULT uuid_generate_v4();

CREATE INDEX idx_refresh_tokens_family ON refresh_tokens (family_id);

ALTER TABLE otps
    ADD COLUMN purpose VARCHAR(30) NOT NULL DEFAULT 'SIGNUP'
    CHECK (purpose IN ('SIGNUP', 'PASSWORD_RESET'));
