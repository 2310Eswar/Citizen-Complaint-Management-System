-- ============================================================================
-- U14__google_auth_support.sql
-- Reversible rollback script for V14__google_auth_support.sql.
-- ============================================================================

BEGIN;

ALTER TABLE users DROP CONSTRAINT IF EXISTS uq_users_google_sub;

ALTER TABLE users
    DROP COLUMN IF EXISTS google_sub,
    DROP COLUMN IF EXISTS auth_provider;

COMMIT;
