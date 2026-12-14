-- ============================================================================
-- V11__escalated_status_before_escalation.sql
-- Workflow V2: Persist non-ESCALATED working stage before SLA escalation and
-- preserve it across repeated escalation tiers until escalation is handled.
-- ============================================================================

ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS status_before_escalation VARCHAR(30);

ALTER TABLE complaints
    DROP CONSTRAINT IF EXISTS chk_complaints_status_before_escalation;

ALTER TABLE complaints
    ADD CONSTRAINT chk_complaints_status_before_escalation
        CHECK (status_before_escalation IS NULL
            OR status_before_escalation IN ('SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'AWAITING_REVIEW', 'REOPENED'));

UPDATE complaints
SET status_before_escalation = CASE
    WHEN assigned_officer_id IS NULL THEN 'SUBMITTED'
    WHEN completion_report IS NOT NULL AND BTRIM(completion_report) <> '' THEN 'AWAITING_REVIEW'
    ELSE 'IN_PROGRESS'
END
WHERE status = 'ESCALATED'
  AND status_before_escalation IS NULL;
