-- ============================================================================
-- V2__seed_master_data.sql
-- Production Baseline Master Data: Departments, Categories, 20 SLA Policies,
-- System Settings, and Annual Ticket Counter.
-- NOTE: Contains ZERO demo users, ZERO sample wards, and ZERO test credentials.
-- ============================================================================

-- 1. SEED DEPARTMENTS
INSERT INTO departments (id, name, code, contact_email) VALUES
('d1000000-0000-0000-0000-000000000001', 'Water Supply & Sewerage', 'WTR', 'water.dept@civic.gov'),
('d1000000-0000-0000-0000-000000000002', 'Solid Waste Management', 'SWM', 'waste.dept@civic.gov'),
('d1000000-0000-0000-0000-000000000003', 'Roads & Infrastructure', 'RDS', 'roads.dept@civic.gov'),
('d1000000-0000-0000-0000-000000000004', 'Electrical & Street Lighting', 'ELEC', 'electrical.dept@civic.gov'),
('d1000000-0000-0000-0000-000000000005', 'Health & Sanitation', 'HLTH', 'health.dept@civic.gov');

-- 2. SEED CATEGORIES
INSERT INTO categories (id, department_id, name, default_priority, is_active) VALUES
('c1000000-0000-0000-0000-000000000001', 'd1000000-0000-0000-0000-000000000001', 'Water pipe burst', 'CRITICAL', true),
('c1000000-0000-0000-0000-000000000002', 'd1000000-0000-0000-0000-000000000001', 'Drainage overflow', 'HIGH', true),
('c1000000-0000-0000-0000-000000000003', 'd1000000-0000-0000-0000-000000000002', 'Garbage not collected', 'MEDIUM', true),
('c1000000-0000-0000-0000-000000000004', 'd1000000-0000-0000-0000-000000000003', 'Pothole', 'HIGH', true),
('c1000000-0000-0000-0000-000000000005', 'd1000000-0000-0000-0000-000000000004', 'Street light not working', 'MEDIUM', true);

-- 3. SEED 20 SLA POLICIES (Every Category x Priority combination)
-- Water pipe burst (Default: CRITICAL)
INSERT INTO sla_policies (id, category_id, priority, resolution_hours, escalation_hours) VALUES
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000001', 'CRITICAL', 4, 2),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000001', 'HIGH', 8, 4),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000001', 'MEDIUM', 16, 8),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000001', 'LOW', 24, 12);

-- Drainage overflow (Default: HIGH)
INSERT INTO sla_policies (id, category_id, priority, resolution_hours, escalation_hours) VALUES
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000002', 'CRITICAL', 6, 3),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000002', 'HIGH', 12, 6),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000002', 'MEDIUM', 24, 12),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000002', 'LOW', 48, 24);

-- Garbage not collected (Default: MEDIUM)
INSERT INTO sla_policies (id, category_id, priority, resolution_hours, escalation_hours) VALUES
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000003', 'CRITICAL', 12, 6),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000003', 'HIGH', 18, 9),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000003', 'MEDIUM', 24, 12),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000003', 'LOW', 48, 24);

-- Pothole (Default: HIGH)
INSERT INTO sla_policies (id, category_id, priority, resolution_hours, escalation_hours) VALUES
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000004', 'CRITICAL', 24, 12),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000004', 'HIGH', 72, 24),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000004', 'MEDIUM', 96, 48),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000004', 'LOW', 120, 48);

-- Street light not working (Default: MEDIUM)
INSERT INTO sla_policies (id, category_id, priority, resolution_hours, escalation_hours) VALUES
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000005', 'CRITICAL', 12, 6),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000005', 'HIGH', 24, 12),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000005', 'MEDIUM', 48, 24),
(uuid_generate_v4(), 'c1000000-0000-0000-0000-000000000005', 'LOW', 72, 36);

-- 4. SEED SYSTEM SETTINGS (Dynamic Demo SLA scale)
INSERT INTO system_settings (key, value, description) VALUES
('sla_time_scale', '1.0', 'Multiplier for SLA hours (1.0 = standard hours, 0.016667 = demo mode where 1 hour = 1 minute)');

-- 5. SEED TICKET COUNTER FOR YEAR 2026
INSERT INTO ticket_counters (year, current_val) VALUES
(2026, 0);
