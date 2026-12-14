-- ============================================================================
-- U13__ulbs_and_real_ward_boundaries.sql
-- Reversible rollback script for V13__ulbs_and_real_ward_boundaries.sql.
-- NOTE: Removing ULB-imported wards requires reassigning any complaints/officers
-- referencing those imported wards first; protected Ward 99 and legacy custom
-- wards (ulb_id IS NULL) remain intact.
-- ============================================================================

BEGIN;

-- 1. Re-point any open references from imported ULB wards back to protected Ward 99 safely
UPDATE complaints
SET ward_id = (SELECT id FROM wards WHERE ward_number = 99 AND is_protected = TRUE LIMIT 1)
WHERE ward_id IN (SELECT id FROM wards WHERE ulb_id IS NOT NULL);

UPDATE officers
SET ward_id = NULL
WHERE ward_id IN (SELECT id FROM wards WHERE ulb_id IS NOT NULL);

-- 2. Remove ULB-imported wards so global ward_number/name uniqueness can be restored
DELETE FROM wards WHERE ulb_id IS NOT NULL;

-- 3. Restore dummy empty-ocean polygon for Ward 99 so boundary NOT NULL holds cleanly
UPDATE wards
SET boundary = ST_Multi(ST_GeomFromText('POLYGON((0.0 0.0, 0.0001 0.0, 0.0001 0.0001, 0.0 0.0001, 0.0 0.0))', 4326)),
    area_sq_km = 0.00
WHERE ward_number = 99 AND boundary IS NULL;

-- 4. Drop V13 indexes and constraints
DROP INDEX IF EXISTS idx_wards_bbox;
DROP INDEX IF EXISTS idx_wards_source_status;
DROP INDEX IF EXISTS idx_wards_ulb_id;
DROP INDEX IF EXISTS uq_wards_protected_system;
DROP INDEX IF EXISTS uq_wards_custom_lower_name;
DROP INDEX IF EXISTS uq_wards_custom_number;

ALTER TABLE wards DROP CONSTRAINT IF EXISTS uq_wards_ulb_ward_code;

-- 5. Drop V13 columns from wards and drop ulbs table
ALTER TABLE wards
    DROP COLUMN IF EXISTS source_guid,
    DROP COLUMN IF EXISTS source_status,
    DROP COLUMN IF EXISTS centroid_lng,
    DROP COLUMN IF EXISTS centroid_lat,
    DROP COLUMN IF EXISTS max_lng,
    DROP COLUMN IF EXISTS max_lat,
    DROP COLUMN IF EXISTS min_lng,
    DROP COLUMN IF EXISTS min_lat,
    DROP COLUMN IF EXISTS source_name,
    DROP COLUMN IF EXISTS ward_code,
    DROP COLUMN IF EXISTS ulb_id;

ALTER TABLE wards
    ALTER COLUMN area_sq_km TYPE NUMERIC(8, 2),
    ALTER COLUMN boundary SET NOT NULL,
    ALTER COLUMN name TYPE VARCHAR(100);

DROP INDEX IF EXISTS idx_ulbs_name;
DROP INDEX IF EXISTS idx_ulbs_district_name;
DROP TABLE IF EXISTS ulbs;

-- 6. Restore V1/V5 global constraints
ALTER TABLE wards ADD CONSTRAINT wards_ward_number_key UNIQUE (ward_number);
CREATE UNIQUE INDEX IF NOT EXISTS uq_wards_lower_name ON wards (LOWER(name));

COMMIT;
