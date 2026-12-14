-- ============================================================================
-- V6__phase4_complaint_submission_and_attachments.sql
-- Phase 4: Complaint Submission, Geotagging, Idempotency, Geography GiST, Photos
-- ============================================================================

-- 1. COMPLAINTS: accuracy, address_source, photo_location_matches
ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS accuracy_m DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS address_source VARCHAR(20) NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN IF NOT EXISTS photo_location_matches BOOLEAN;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_complaints_address_source'
    ) THEN
        ALTER TABLE complaints
            ADD CONSTRAINT chk_complaints_address_source CHECK (address_source IN ('GEOCODED', 'MANUAL'));
    END IF;
END $$;

-- Functional GiST index on geography cast so ST_DWithin(location::geography, ..., 50.0) uses an index scan
CREATE INDEX IF NOT EXISTS idx_complaints_location_geog_gist
    ON complaints USING GIST ((location::geography));

-- Partial index for active root complaints per category
CREATE INDEX IF NOT EXISTS idx_complaints_root_active_cat
    ON complaints (category_id, created_at)
    WHERE parent_complaint_id IS NULL
      AND status NOT IN ('RESOLVED', 'CLOSED', 'REJECTED');

-- Prevent the same citizen from linking twice to the same parent complaint
CREATE UNIQUE INDEX IF NOT EXISTS uq_complaints_citizen_parent
    ON complaints (citizen_id, parent_complaint_id)
    WHERE parent_complaint_id IS NOT NULL;

-- 2. COMPLAINT ATTACHMENTS: SHA-256, dimensions, thumbnail reference, magic verification, EXIF match
ALTER TABLE complaint_attachments
    ADD COLUMN IF NOT EXISTS sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS width INT,
    ADD COLUMN IF NOT EXISTS height INT,
    ADD COLUMN IF NOT EXISTS thumbnail_filename VARCHAR(255),
    ADD COLUMN IF NOT EXISTS magic_verified BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS photo_location_matches BOOLEAN;

-- 3. COMPLAINT IDEMPOTENCY KEYS (24-hour deduplication per citizen)
CREATE TABLE IF NOT EXISTS complaint_idempotency_keys (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    citizen_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    idempotency_key UUID NOT NULL,
    complaint_id UUID NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    response_status INT NOT NULL DEFAULT 201,
    response_payload JSONB NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_idempotency_citizen_key UNIQUE (citizen_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expires_at
    ON complaint_idempotency_keys (expires_at);
