-- ============================================================================
-- V8__phase6_sla_engine_and_escalation.sql
-- Phase 6: SLA cycles, breach outcome tracking, public breach flagging,
--          and idempotent escalation audit columns & unique constraint
-- ============================================================================

-- 1. COMPLAINTS: SLA cycle, breach timestamps, outcome, public flag, reopen timestamp
ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS sla_cycle INT NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS first_breached_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS final_breach_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS sla_outcome VARCHAR(20),
    ADD COLUMN IF NOT EXISTS public_sla_flagged BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS reopened_at TIMESTAMP WITH TIME ZONE;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_complaints_sla_outcome') THEN
        ALTER TABLE complaints
            ADD CONSTRAINT chk_complaints_sla_outcome CHECK (sla_outcome IS NULL OR sla_outcome IN ('MET', 'BREACHED'));
    END IF;
END $$;

-- Index for stale AWAITING_INFO visibility query
CREATE INDEX IF NOT EXISTS idx_complaints_awaiting_info_paused
    ON complaints (sla_paused_at)
    WHERE parent_complaint_id IS NULL
      AND status = 'AWAITING_INFO'
      AND sla_paused_at IS NOT NULL;

-- 2. ESCALATIONS: window snapshots, SLA cycle, unique key (complaint_id, sla_cycle, to_level), previous-handler index
ALTER TABLE escalations
    ADD COLUMN IF NOT EXISTS due_before TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS due_after TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS sla_cycle INT NOT NULL DEFAULT 1;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_escalations_complaint_cycle_level') THEN
        ALTER TABLE escalations
            ADD CONSTRAINT uq_escalations_complaint_cycle_level UNIQUE (complaint_id, sla_cycle, to_level);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_escalations_prev_officer
    ON escalations (complaint_id, previous_officer_id);
