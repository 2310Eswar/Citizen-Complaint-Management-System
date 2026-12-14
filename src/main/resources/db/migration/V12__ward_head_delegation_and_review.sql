-- ============================================================================
-- V12__ward_head_delegation_and_review.sql
-- Multi-tier delegation: Citizen -> Dept Head (L2) -> Ward Head (L1) -> Field Officer (L0)
-- -> Ward Head Review (AWAITING_WARD_REVIEW) -> Dept Head Review (AWAITING_REVIEW) -> RESOLVED.
-- ============================================================================

ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS ward_head_id UUID REFERENCES officers(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS ward_review_note TEXT;

CREATE INDEX IF NOT EXISTS idx_complaints_ward_head
    ON complaints (ward_head_id)
    WHERE parent_complaint_id IS NULL
      AND ward_head_id IS NOT NULL;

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
          AND c.conname IN ('chk_complaints_status', 'chk_complaints_previous_status', 'chk_complaints_status_before_escalation')
    LOOP
        EXECUTE format('ALTER TABLE complaints DROP CONSTRAINT IF EXISTS %I', con_rec.conname);
    END LOOP;
END $$;

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_status CHECK (status IN (
        'SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS',
        'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED',
        'AWAITING_INFO', 'RESOLVED', 'CLOSED', 'REJECTED', 'REOPENED'
    ));

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_previous_status CHECK (
        previous_status IS NULL OR previous_status IN (
            'SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS',
            'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED'
        )
    );

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_status_before_escalation CHECK (
        status_before_escalation IS NULL OR status_before_escalation IN (
            'SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS',
            'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'REOPENED'
        )
    );

DROP INDEX IF EXISTS idx_complaints_sla_active;
CREATE INDEX idx_complaints_sla_active ON complaints (sla_due_at)
    WHERE status IN ('SUBMITTED', 'WARD_ASSIGNED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_WARD_REVIEW', 'AWAITING_REVIEW', 'ESCALATED', 'REOPENED')
      AND sla_paused_at IS NULL;
