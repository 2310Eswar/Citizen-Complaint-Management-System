-- ============================================================================
-- V5__phase3_master_data_and_audit.sql
-- Phase 3 Master Data, Optimistic Locking, System Ward 99, Audit Log & Hooks
-- ============================================================================

-- 1. DEPARTMENTS: deactivation, optimistic lock, updated_at, case-insensitive uniqueness
ALTER TABLE departments
    ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE UNIQUE INDEX IF NOT EXISTS uq_departments_lower_name ON departments (LOWER(name));
CREATE UNIQUE INDEX IF NOT EXISTS uq_departments_lower_code ON departments (LOWER(code));

-- 2. CATEGORIES: optimistic lock, updated_at, case-insensitive uniqueness per department
ALTER TABLE categories
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE UNIQUE INDEX IF NOT EXISTS uq_categories_dept_lower_name ON categories (department_id, LOWER(name));

-- 3. WARDS: deactivation, protected flag, optimistic lock, updated_at, and Ward 99 (Unassigned)
ALTER TABLE wards
    ADD COLUMN IF NOT EXISTS is_active BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS is_protected BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE UNIQUE INDEX IF NOT EXISTS uq_wards_lower_name ON wards (LOWER(name));

INSERT INTO wards (ward_number, name, boundary, area_sq_km, is_active, is_protected)
VALUES (
    99,
    'Unassigned',
    ST_Multi(ST_GeomFromText('POLYGON((0.0 0.0, 0.0001 0.0, 0.0001 0.0001, 0.0 0.0001, 0.0 0.0))', 4326)),
    0.00,
    TRUE,
    TRUE
)
ON CONFLICT (ward_number) DO UPDATE
SET name = EXCLUDED.name,
    is_protected = TRUE,
    is_active = TRUE;

-- 4. SLA POLICIES: optimistic lock and updated_at
ALTER TABLE sla_policies
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

-- 5. OFFICERS: optimistic lock and updated_at
ALTER TABLE officers
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;

-- 6. COMPLAINTS: Phase 5 reassignment hook flag when an officer is deactivated
ALTER TABLE complaints
    ADD COLUMN IF NOT EXISTS needs_reassignment BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX IF NOT EXISTS idx_complaints_needs_reassignment
    ON complaints (needs_reassignment)
    WHERE needs_reassignment = TRUE;

-- 7. SYSTEM SETTINGS: audit actor and optimistic lock
ALTER TABLE system_settings
    ADD COLUMN IF NOT EXISTS updated_by_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;

-- 8. ADMIN AUDIT LOGS TABLE
CREATE TABLE IF NOT EXISTS admin_audit_logs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    actor_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    actor_email VARCHAR(150),
    action VARCHAR(60) NOT NULL,
    entity_type VARCHAR(60) NOT NULL,
    entity_id UUID,
    before_state JSONB,
    after_state JSONB,
    ip_address VARCHAR(64),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_audit_entity ON admin_audit_logs (entity_type, entity_id);
CREATE INDEX IF NOT EXISTS idx_audit_actor ON admin_audit_logs (actor_user_id);
CREATE INDEX IF NOT EXISTS idx_audit_action ON admin_audit_logs (action);
CREATE INDEX IF NOT EXISTS idx_audit_created_at ON admin_audit_logs (created_at DESC);
