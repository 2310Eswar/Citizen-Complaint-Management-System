-- ============================================================================
-- V7__phase5_workflow_and_state_machine.sql
-- Phase 5: Append-only history trigger, officer workflow indexes, queue flags,
--          and comment visibility / attachment support
-- ============================================================================

-- 1. COMPLAINTS: assignment timestamp and department head queue flag
ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS assigned_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS unassigned_queue BOOLEAN NOT NULL DEFAULT FALSE;

-- Partial index for officer queues (open root complaints routed by dept/ward/status/sla_due_at)
CREATE INDEX IF NOT EXISTS idx_complaints_officer_queue
    ON complaints (department_id, ward_id, status, sla_due_at)
    WHERE parent_complaint_id IS NULL
      AND status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED');

-- Partial index supporting least-loaded officer workload & least-recently-assigned tie-break
CREATE INDEX IF NOT EXISTS idx_complaints_officer_workload
    ON complaints (assigned_officer_id, assigned_at)
    WHERE parent_complaint_id IS NULL
      AND assigned_officer_id IS NOT NULL
      AND status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED');

-- Partial index for unassigned / department-head queue items
CREATE INDEX IF NOT EXISTS idx_complaints_unassigned_queue
    ON complaints (department_id, sla_due_at)
    WHERE parent_complaint_id IS NULL
      AND unassigned_queue = TRUE
      AND status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED');

-- 2. COMPLAINT HISTORY: privacy-safe actor role label + append-only DB trigger
ALTER TABLE complaint_history
    ADD COLUMN IF NOT EXISTS actor_role VARCHAR(40),
    ADD COLUMN IF NOT EXISTS is_internal BOOLEAN NOT NULL DEFAULT FALSE;

CREATE OR REPLACE FUNCTION prevent_complaint_history_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'complaint_history is strictly append-only: % operation is forbidden', TG_OP;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_complaint_history_append_only ON complaint_history;
CREATE TRIGGER trg_complaint_history_append_only
    BEFORE UPDATE OR DELETE ON complaint_history
    FOR EACH ROW
    EXECUTE FUNCTION prevent_complaint_history_mutation();

-- 3. COMMENTS: PUBLIC vs INTERNAL visibility, author role label, optional verified attachment link
ALTER TABLE comments
    ADD COLUMN IF NOT EXISTS visibility VARCHAR(20) NOT NULL DEFAULT 'PUBLIC',
    ADD COLUMN IF NOT EXISTS attachment_id UUID REFERENCES complaint_attachments(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS author_role VARCHAR(40);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_comments_visibility'
    ) THEN
        ALTER TABLE comments
            ADD CONSTRAINT chk_comments_visibility CHECK (visibility IN ('PUBLIC', 'INTERNAL'));
    END IF;
END $$;
