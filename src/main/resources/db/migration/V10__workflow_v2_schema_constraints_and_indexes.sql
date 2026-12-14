-- ============================================================================
-- V10__workflow_v2_schema_constraints_and_indexes.sql
-- Workflow V2 Schema, Single Active Department Head Enforcement, DB Sync Trigger,
-- AWAITING_REVIEW, Resumable previous_status, Attachment & Comment Visibility,
-- SLA Active Index Update, Unique Normalized Contacts & Notification Preferences.
-- ============================================================================

-- 1. OFFICERS: mirror users.is_active via DB trigger (no drift) & enforce 1 active L2 per dept
ALTER TABLE officers
    ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE;

UPDATE officers o
SET is_active = u.is_active
FROM users u
WHERE o.user_id = u.id;

CREATE OR REPLACE FUNCTION fn_sync_officer_active_from_user()
RETURNS TRIGGER AS $$
BEGIN
    UPDATE officers
    SET is_active = NEW.is_active,
        updated_at = CURRENT_TIMESTAMP
    WHERE user_id = NEW.id
      AND is_active IS DISTINCT FROM NEW.is_active;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_users_sync_officer_active ON users;
CREATE TRIGGER trg_users_sync_officer_active
    AFTER INSERT OR UPDATE OF is_active ON users
    FOR EACH ROW
    EXECUTE FUNCTION fn_sync_officer_active_from_user();

CREATE OR REPLACE FUNCTION fn_sync_officer_active_from_officer()
RETURNS TRIGGER AS $$
DECLARE
    v_user_active BOOLEAN;
BEGIN
    SELECT u.is_active INTO v_user_active FROM users u WHERE u.id = NEW.user_id;
    IF v_user_active IS NOT NULL THEN
        NEW.is_active := v_user_active;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_officers_sync_user_active ON officers;
CREATE TRIGGER trg_officers_sync_user_active
    BEFORE INSERT OR UPDATE OF user_id, is_active ON officers
    FOR EACH ROW
    EXECUTE FUNCTION fn_sync_officer_active_from_officer();

-- Normalize any pre-existing duplicate active Level 2 officers per department:
-- Keep lowest officer id active; deactivate any duplicate active L2 officers (triggers mirror to officers.is_active).
WITH ranked_l2 AS (
    SELECT o.id,
           o.user_id,
           o.department_id,
           ROW_NUMBER() OVER (PARTITION BY o.department_id ORDER BY o.id ASC) AS rn
    FROM officers o
    JOIN users u ON u.id = o.user_id
    WHERE o.level = 2
      AND u.is_active = TRUE
)
UPDATE users u
SET is_active = FALSE,
    updated_at = CURRENT_TIMESTAMP
FROM ranked_l2 r
WHERE u.id = r.user_id
  AND r.rn > 1;

-- Synchronize departments.head_officer_id with the single active Level 2 officer (or NULL if none active)
UPDATE departments d
SET head_officer_id = (
    SELECT o.id
    FROM officers o
    WHERE o.department_id = d.id
      AND o.level = 2
      AND o.is_active = TRUE
    ORDER BY o.id ASC
    LIMIT 1
);

-- Database-level guarantee: at most one active Department Head (level = 2) per department
CREATE UNIQUE INDEX IF NOT EXISTS uq_officers_single_active_dept_head
    ON officers (department_id)
    WHERE level = 2 AND is_active = TRUE;

-- 2. COMPLAINTS: AWAITING_REVIEW, previous_status, completion_report, escalation_handler_id
ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS previous_status VARCHAR(30),
    ADD COLUMN IF NOT EXISTS completion_report TEXT,
    ADD COLUMN IF NOT EXISTS escalation_handler_id UUID REFERENCES officers(id) ON DELETE SET NULL;

-- Drop any existing status check constraint dynamically and recreate with AWAITING_REVIEW
DO $$
DECLARE
    con_rec RECORD;
BEGIN
    FOR con_rec IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON c.conrelid = t.oid
        WHERE t.relname = 'complaints'
          AND c.contype = 'c'
          AND pg_get_constraintdef(c.oid) ILIKE '%SUBMITTED%'
          AND pg_get_constraintdef(c.oid) ILIKE '%status%'
    LOOP
        EXECUTE format('ALTER TABLE complaints DROP CONSTRAINT IF EXISTS %I', con_rec.conname);
    END LOOP;
END $$;

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_status CHECK (status IN (
        'SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_REVIEW', 'ESCALATED',
        'AWAITING_INFO', 'RESOLVED', 'CLOSED', 'REJECTED', 'REOPENED'
    ));

ALTER TABLE complaints
    DROP CONSTRAINT IF EXISTS chk_complaints_previous_status;

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_previous_status CHECK (
        previous_status IS NULL OR previous_status IN (
            'SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED'
        )
    );

UPDATE complaints
SET previous_status = 'IN_PROGRESS'
WHERE status = 'AWAITING_INFO'
  AND previous_status IS NULL;

-- Recreate active SLA partial index including AWAITING_REVIEW (SLA continues during Dept Head review)
DROP INDEX IF EXISTS idx_complaints_sla_active;
CREATE INDEX idx_complaints_sla_active ON complaints (sla_due_at)
    WHERE status IN ('SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
      AND sla_paused_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_complaints_escalation_handler
    ON complaints (escalation_handler_id)
    WHERE parent_complaint_id IS NULL
      AND escalation_handler_id IS NOT NULL;

-- 3. ATTACHMENTS: citizen_visible flag (BEFORE & CITIZEN_REPLY visible; AFTER hidden until approved)
ALTER TABLE complaint_attachments
    ADD COLUMN IF NOT EXISTS citizen_visible BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE complaint_attachments a
SET citizen_visible = TRUE
FROM complaints c
WHERE a.complaint_id = c.id
  AND (
      a.attachment_type IN ('BEFORE', 'CITIZEN_REPLY')
      OR c.status IN ('RESOLVED', 'CLOSED')
  );

-- 4. COMMENTS & HISTORY: comment_kind classification + wider role title strings for "Department Head, <Dept>"
ALTER TABLE comments
    ADD COLUMN IF NOT EXISTS comment_kind VARCHAR(30) NOT NULL DEFAULT 'CITIZEN_COMMENT',
    ALTER COLUMN author_role TYPE VARCHAR(160);

ALTER TABLE complaint_history
    ALTER COLUMN actor_role TYPE VARCHAR(160);

UPDATE comments
SET comment_kind = CASE
    WHEN is_citizen_reply = TRUE THEN 'CITIZEN_REPLY'
    WHEN visibility = 'INTERNAL' THEN 'INTERNAL_NOTE'
    WHEN visibility = 'PUBLIC' THEN 'PUBLIC_UPDATE'
    ELSE 'CITIZEN_COMMENT'
END
WHERE comment_kind = 'CITIZEN_COMMENT';

ALTER TABLE comments
    DROP CONSTRAINT IF EXISTS chk_comments_kind;

ALTER TABLE comments
    ADD CONSTRAINT chk_comments_kind CHECK (comment_kind IN (
        'SYSTEM', 'PUBLIC_UPDATE', 'INFO_REQUEST', 'CITIZEN_REPLY',
        'CITIZEN_COMMENT', 'INTERNAL_NOTE', 'NEEDS_INFO_FLAG'
    ));

-- 5. ESCALATIONS: record optional skipped supervisor levels
ALTER TABLE escalations
    ADD COLUMN IF NOT EXISTS skipped_levels VARCHAR(20);

-- 6. USERS & OTPS: notification preferences, normalized contacts & OTP contact-change purposes
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS notification_preferences JSONB NOT NULL DEFAULT '{"emailUpdates": true, "slaAlerts": true}'::jsonb;

-- Safely normalize lowercase emails when collision-free, then enforce case-insensitive unique index
DO $$
BEGIN
    UPDATE users u
    SET email = LOWER(TRIM(u.email))
    WHERE u.email IS NOT NULL
      AND u.email <> LOWER(TRIM(u.email))
      AND NOT EXISTS (
          SELECT 1 FROM users o
          WHERE o.id <> u.id
            AND LOWER(o.email) = LOWER(TRIM(u.email))
      );

    -- Safely normalize 10-digit Indian mobiles without country code to +91...
    UPDATE users u
    SET mobile = '+91' || TRIM(u.mobile)
    WHERE u.mobile IS NOT NULL
      AND TRIM(u.mobile) ~ '^[6-9][0-9]{9}$'
      AND NOT EXISTS (
          SELECT 1 FROM users o
          WHERE o.id <> u.id
            AND o.mobile = '+91' || TRIM(u.mobile)
      );
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_lower_email
    ON users (LOWER(email))
    WHERE email IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_mobile
    ON users (mobile)
    WHERE mobile IS NOT NULL;

DO $$
DECLARE
    con_rec RECORD;
BEGIN
    FOR con_rec IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON c.conrelid = t.oid
        WHERE t.relname = 'otps'
          AND c.contype = 'c'
          AND pg_get_constraintdef(c.oid) ILIKE '%purpose%'
    LOOP
        EXECUTE format('ALTER TABLE otps DROP CONSTRAINT IF EXISTS %I', con_rec.conname);
    END LOOP;
END $$;

ALTER TABLE otps
    ADD CONSTRAINT chk_otps_purpose CHECK (purpose IN (
        'SIGNUP', 'PASSWORD_RESET', 'CONTACT_CHANGE_EMAIL', 'CONTACT_CHANGE_MOBILE'
    ));
