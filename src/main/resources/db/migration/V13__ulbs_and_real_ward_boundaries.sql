-- ============================================================================
-- V13__ulbs_and_real_ward_boundaries.sql
-- Add Tamil Nadu ULBs table and extend wards with real MultiPolygon boundaries,
-- bounding box prefilters, centroids, source metadata, and ULB-scoped uniqueness.
-- Preserves existing legacy/custom wards and protected System Ward 99 (Unassigned).
-- ============================================================================

-- 1. URBAN LOCAL BODIES (ULBs)
CREATE TABLE IF NOT EXISTS ulbs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    ulb_code VARCHAR(20) NOT NULL,
    name VARCHAR(150) NOT NULL,
    district_name VARCHAR(150) NOT NULL,
    district_code VARCHAR(20),
    state_code VARCHAR(10) NOT NULL DEFAULT '33',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_ulbs_ulb_code UNIQUE (ulb_code)
);

CREATE INDEX IF NOT EXISTS idx_ulbs_district_name ON ulbs (LOWER(district_name));
CREATE INDEX IF NOT EXISTS idx_ulbs_name ON ulbs (LOWER(name));

-- 2. RELAX GLOBAL WARDS CONSTRAINTS SO MULTI-ULB WARDS CAN SHARE NUMBERS/NAMES
DO $$
DECLARE
    con_rec RECORD;
BEGIN
    FOR con_rec IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON c.conrelid = t.oid
        JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = ANY (c.conkey)
        WHERE t.relname = 'wards'
          AND c.contype = 'u'
          AND array_length(c.conkey, 1) = 1
          AND a.attname = 'ward_number'
    LOOP
        EXECUTE format('ALTER TABLE wards DROP CONSTRAINT IF EXISTS %I', con_rec.conname);
    END LOOP;
END $$;

DROP INDEX IF EXISTS uq_wards_lower_name;

-- 3. EXTEND WARDS SCHEMA
ALTER TABLE wards
    ALTER COLUMN name TYPE VARCHAR(150),
    ALTER COLUMN boundary DROP NOT NULL,
    ALTER COLUMN area_sq_km TYPE NUMERIC(10, 4);

ALTER TABLE wards
    ADD COLUMN IF NOT EXISTS ulb_id UUID REFERENCES ulbs(id) ON DELETE RESTRICT,
    ADD COLUMN IF NOT EXISTS ward_code VARCHAR(30),
    ADD COLUMN IF NOT EXISTS source_name VARCHAR(200),
    ADD COLUMN IF NOT EXISTS min_lat DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS min_lng DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS max_lat DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS max_lng DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS centroid_lat DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS centroid_lng DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS source_status VARCHAR(30),
    ADD COLUMN IF NOT EXISTS source_guid VARCHAR(80);

-- 4. KEEP WARD 99 PROTECTED ("Unassigned", NO BOUNDARY) & BACKFILL EXISTING WARDS
UPDATE wards
SET boundary = NULL,
    area_sq_km = 0.0000,
    min_lat = NULL,
    min_lng = NULL,
    max_lat = NULL,
    max_lng = NULL,
    centroid_lat = NULL,
    centroid_lng = NULL,
    is_protected = TRUE,
    is_active = TRUE
WHERE ward_number = 99
  AND ulb_id IS NULL;

UPDATE wards
SET min_lat = ST_YMin(boundary),
    min_lng = ST_XMin(boundary),
    max_lat = ST_YMax(boundary),
    max_lng = ST_XMax(boundary),
    centroid_lat = ST_Y(ST_Centroid(boundary)),
    centroid_lng = ST_X(ST_Centroid(boundary))
WHERE boundary IS NOT NULL
  AND (min_lat IS NULL OR centroid_lat IS NULL);

-- 5. SCOPED UNIQUENESS & SPATIAL / LOOKUP INDEXES
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'uq_wards_ulb_ward_code'
    ) THEN
        ALTER TABLE wards ADD CONSTRAINT uq_wards_ulb_ward_code UNIQUE (ulb_id, ward_code);
    END IF;
END $$;

-- Protect legacy/custom wards (ulb_id IS NULL) and single System Ward 99 from collisions
CREATE UNIQUE INDEX IF NOT EXISTS uq_wards_custom_number
    ON wards (ward_number)
    WHERE ulb_id IS NULL AND is_protected = FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uq_wards_custom_lower_name
    ON wards (LOWER(name))
    WHERE ulb_id IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_wards_protected_system
    ON wards (is_protected)
    WHERE is_protected = TRUE;

CREATE INDEX IF NOT EXISTS idx_wards_ulb_id ON wards (ulb_id);
CREATE INDEX IF NOT EXISTS idx_wards_source_status ON wards (source_status);
CREATE INDEX IF NOT EXISTS idx_wards_bbox
    ON wards (min_lat, max_lat, min_lng, max_lng)
    WHERE is_active = TRUE AND is_protected = FALSE AND boundary IS NOT NULL;
