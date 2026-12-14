-- ============================================================================
-- V1__init_schema.sql
-- Citizen Complaint Reporting System Database Schema
-- Spatial Engine: PostGIS (SRID 4326)
-- Concurrency: ShedLock, Optimistic Locking, Per-Year Ticket Counters
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS "postgis";

-- 1. USERS TABLE
CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    full_name VARCHAR(150) NOT NULL,
    email VARCHAR(150) UNIQUE NOT NULL,
    mobile VARCHAR(20) UNIQUE NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(30) NOT NULL CHECK (role IN ('CITIZEN', 'OFFICER', 'ADMIN')),
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    failed_login_attempts INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMP WITH TIME ZONE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 2. DEPARTMENTS TABLE
CREATE TABLE departments (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    name VARCHAR(120) UNIQUE NOT NULL,
    code VARCHAR(20) UNIQUE NOT NULL,
    head_officer_id UUID,
    contact_email VARCHAR(150),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 3. WARDS TABLE (MultiPolygon, SRID 4326)
CREATE TABLE wards (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    ward_number INT UNIQUE NOT NULL,
    name VARCHAR(100) NOT NULL,
    boundary GEOMETRY(MultiPolygon, 4326) NOT NULL,
    area_sq_km NUMERIC(8, 2),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_wards_boundary_gist ON wards USING GIST (boundary);

-- 4. OFFICERS TABLE
CREATE TABLE officers (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    user_id UUID UNIQUE NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    department_id UUID NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    ward_id UUID REFERENCES wards(id) ON DELETE SET NULL,
    level INT NOT NULL CHECK (level BETWEEN 0 AND 3),
    designation VARCHAR(100) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Add foreign key constraint for department head
ALTER TABLE departments
    ADD CONSTRAINT fk_departments_head_officer
    FOREIGN KEY (head_officer_id) REFERENCES officers(id) ON DELETE SET NULL;

-- 5. CATEGORIES TABLE
CREATE TABLE categories (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    department_id UUID NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    name VARCHAR(100) NOT NULL,
    default_priority VARCHAR(20) NOT NULL DEFAULT 'MEDIUM' CHECK (default_priority IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_category_dept_name UNIQUE (department_id, name)
);

-- 6. SLA POLICIES TABLE
CREATE TABLE sla_policies (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    category_id UUID NOT NULL REFERENCES categories(id) ON DELETE CASCADE,
    priority VARCHAR(20) NOT NULL CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    resolution_hours INT NOT NULL CHECK (resolution_hours > 0),
    escalation_hours INT NOT NULL CHECK (escalation_hours > 0),
    CONSTRAINT uq_sla_category_priority UNIQUE (category_id, priority)
);

-- 7. COMPLAINTS TABLE (Core Grievance Entity)
CREATE TABLE complaints (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    ticket_no VARCHAR(30) UNIQUE NOT NULL,
    citizen_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    parent_complaint_id UUID REFERENCES complaints(id) ON DELETE SET NULL,
    category_id UUID NOT NULL REFERENCES categories(id) ON DELETE RESTRICT,
    department_id UUID NOT NULL REFERENCES departments(id) ON DELETE RESTRICT,
    ward_id UUID REFERENCES wards(id) ON DELETE SET NULL,
    assigned_officer_id UUID REFERENCES officers(id) ON DELETE SET NULL,
    priority VARCHAR(20) NOT NULL CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    status VARCHAR(30) NOT NULL CHECK (status IN (
        'SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'ESCALATED',
        'AWAITING_INFO', 'RESOLVED', 'CLOSED', 'REJECTED', 'REOPENED'
    )),
    escalation_level INT NOT NULL DEFAULT 0 CHECK (escalation_level BETWEEN 0 AND 3),
    location GEOMETRY(Point, 4326) NOT NULL,
    address_text TEXT NOT NULL,
    description TEXT NOT NULL,
    is_anonymous BOOLEAN NOT NULL DEFAULT FALSE,
    affected_count INT NOT NULL DEFAULT 1,
    sla_window_seconds BIGINT NOT NULL,
    sla_due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    sla_paused_at TIMESTAMP WITH TIME ZONE,
    paused_duration_seconds BIGINT NOT NULL DEFAULT 0,
    warning_75_sent BOOLEAN NOT NULL DEFAULT FALSE,
    warning_90_sent BOOLEAN NOT NULL DEFAULT FALSE,
    resolved_at TIMESTAMP WITH TIME ZONE,
    closed_at TIMESTAMP WITH TIME ZONE,
    version INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Spatial and Performance Indexes on Complaints
CREATE INDEX idx_complaints_location_gist ON complaints USING GIST (location);
CREATE INDEX idx_complaints_ticket_no ON complaints (ticket_no);
CREATE INDEX idx_complaints_status ON complaints (status);
CREATE INDEX idx_complaints_department ON complaints (department_id);
CREATE INDEX idx_complaints_ward ON complaints (ward_id);
CREATE INDEX idx_complaints_citizen ON complaints (citizen_id);
CREATE INDEX idx_complaints_assigned_officer ON complaints (assigned_officer_id);
CREATE INDEX idx_complaints_parent ON complaints (parent_complaint_id);

-- Partial index for active SLA scheduler monitoring
CREATE INDEX idx_complaints_sla_active ON complaints (sla_due_at)
WHERE status IN ('SUBMITTED', 'ASSIGNED', 'IN_PROGRESS', 'ESCALATED', 'REOPENED')
  AND sla_paused_at IS NULL;

-- 8. COMPLAINT ATTACHMENTS TABLE
CREATE TABLE complaint_attachments (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    complaint_id UUID NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    stored_filename VARCHAR(255) NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    mime_type VARCHAR(100) NOT NULL,
    file_size BIGINT NOT NULL,
    attachment_type VARCHAR(30) NOT NULL CHECK (attachment_type IN ('BEFORE', 'AFTER', 'CITIZEN_REPLY')),
    uploaded_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_attachments_complaint ON complaint_attachments (complaint_id);

-- 9. COMPLAINT HISTORY (Append-Only Audit Trail)
CREATE TABLE complaint_history (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    complaint_id UUID NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    from_status VARCHAR(30),
    to_status VARCHAR(30) NOT NULL,
    changed_by_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    remarks TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_history_complaint ON complaint_history (complaint_id);

-- 10. ESCALATIONS TABLE
CREATE TABLE escalations (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    complaint_id UUID NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    from_level INT NOT NULL,
    to_level INT NOT NULL,
    previous_officer_id UUID REFERENCES officers(id) ON DELETE SET NULL,
    new_officer_id UUID REFERENCES officers(id) ON DELETE SET NULL,
    breach_reason TEXT NOT NULL,
    escalated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_escalations_complaint ON escalations (complaint_id);

-- 11. COMMENTS TABLE (Discussion & Citizen Reply during AWAITING_INFO)
CREATE TABLE comments (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    complaint_id UUID NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    message TEXT NOT NULL,
    attachment_url VARCHAR(255),
    is_citizen_reply BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_comments_complaint ON comments (complaint_id);

-- 12. FEEDBACK TABLE (Citizen Ratings on Resolution)
CREATE TABLE feedback (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    complaint_id UUID UNIQUE NOT NULL REFERENCES complaints(id) ON DELETE CASCADE,
    citizen_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    rating INT NOT NULL CHECK (rating BETWEEN 1 AND 5),
    comment TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 13. NOTIFICATIONS TABLE
CREATE TABLE notifications (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    complaint_id UUID REFERENCES complaints(id) ON DELETE SET NULL,
    title VARCHAR(200) NOT NULL,
    message TEXT NOT NULL,
    channel VARCHAR(30) NOT NULL CHECK (channel IN ('EMAIL', 'SMS', 'IN_APP', 'WEBSOCKET')),
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    sent_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_notifications_user ON notifications (user_id, is_read);

-- 14. OTPS TABLE (HMAC-SHA256 Hashed OTP Verification)
CREATE TABLE otps (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    identifier VARCHAR(150) NOT NULL,
    otp_hash VARCHAR(255) NOT NULL,
    salt VARCHAR(64) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    is_verified BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_otps_identifier ON otps (identifier);

-- 15. REFRESH TOKENS TABLE (HttpOnly Cookie Rotation)
CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash VARCHAR(255) UNIQUE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);

-- 16. TICKET COUNTERS TABLE (Atomic per-year ticket generation)
CREATE TABLE ticket_counters (
    year INT PRIMARY KEY,
    current_val BIGINT NOT NULL DEFAULT 0
);

-- 17. SYSTEM SETTINGS TABLE (Dynamic SLA demo scale without server restart)
CREATE TABLE system_settings (
    key VARCHAR(60) PRIMARY KEY,
    value VARCHAR(255) NOT NULL,
    description TEXT,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 18. SHEDLOCK TABLE (Distributed concurrency lock)
CREATE TABLE shedlock (
    name VARCHAR(64) PRIMARY KEY,
    lock_until TIMESTAMP WITH TIME ZONE NOT NULL,
    locked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    locked_by VARCHAR(255) NOT NULL
);
