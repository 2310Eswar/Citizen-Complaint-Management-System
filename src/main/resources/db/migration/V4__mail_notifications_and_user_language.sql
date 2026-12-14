-- ============================================================================
-- V4__mail_notifications_and_user_language.sql
-- Gmail SMTP & Notification Support:
--   1. Persist user preferred language ('en' or 'ta') for localized emails
--   2. Track delivery status (SENT/FAILED/SKIPPED), template_name, and error_code on notifications
-- ============================================================================

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS preferred_language VARCHAR(10) NOT NULL DEFAULT 'en';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_users_preferred_language'
    ) THEN
        ALTER TABLE users
            ADD CONSTRAINT chk_users_preferred_language CHECK (preferred_language IN ('en', 'ta'));
    END IF;
END $$;

ALTER TABLE notifications
    ALTER COLUMN user_id DROP NOT NULL;

ALTER TABLE notifications
    ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'SENT',
    ADD COLUMN IF NOT EXISTS error_code VARCHAR(100),
    ADD COLUMN IF NOT EXISTS template_name VARCHAR(80);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_notifications_status'
    ) THEN
        ALTER TABLE notifications
            ADD CONSTRAINT chk_notifications_status CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'SKIPPED'));
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_notifications_channel_status_sent
    ON notifications (channel, status, sent_at);
