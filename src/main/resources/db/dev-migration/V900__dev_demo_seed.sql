-- ============================================================================
-- V900__dev_demo_seed.sql
-- DEV ONLY SEED: Sample Wards and Demo Users/Officers.
-- Included ONLY when spring.profiles.active includes 'dev'.
-- The default and prod profiles MUST NOT include this migration.
-- Demo Password for all seeded dev accounts: DemoPass@2026 (BCrypt strength 12)
-- ============================================================================

-- 1. SEED SAMPLE WARDS (Valid PostGIS MultiPolygons in SRID 4326)
INSERT INTO wards (id, ward_number, name, boundary, area_sq_km) VALUES
(
    'f1000000-0000-0000-0000-000000000001',
    1,
    'Central Business Ward (Sample Demo)',
    ST_Multi(ST_GeomFromText('POLYGON((80.2500 13.0600, 80.2900 13.0600, 80.2900 13.1000, 80.2500 13.1000, 80.2500 13.0600))', 4326)),
    12.50
),
(
    'f1000000-0000-0000-0000-000000000002',
    2,
    'North Residential Ward (Sample Demo)',
    ST_Multi(ST_GeomFromText('POLYGON((80.2500 13.1000, 80.2900 13.1000, 80.2900 13.1400, 80.2500 13.1400, 80.2500 13.1000))', 4326)),
    15.20
),
(
    'f1000000-0000-0000-0000-000000000003',
    3,
    'South Coastal Ward (Sample Demo)',
    ST_Multi(ST_GeomFromText('POLYGON((80.2500 13.0200, 80.2900 13.0200, 80.2900 13.0600, 80.2500 13.0600, 80.2500 13.0200))', 4326)),
    14.80
),
(
    'f1000000-0000-0000-0000-000000000004',
    4,
    'East Tech Corridor Ward (Sample Demo)',
    ST_Multi(ST_GeomFromText('POLYGON((80.2900 13.0400, 80.3300 13.0400, 80.3300 13.1000, 80.2900 13.1000, 80.2900 13.0400))', 4326)),
    18.10
)
ON CONFLICT (id) DO NOTHING;

-- 2. SEED DEMO USERS (BCrypt strength 12 for 'DemoPass@2026')
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active) VALUES
-- System Admin
('b1000000-0000-0000-0000-000000000001', 'System Administrator', 'admin@civic.gov', '+919000000001', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'ADMIN', false, true),
-- Commissioner (Level 3)
('b1000000-0000-0000-0000-000000000002', 'Municipal Commissioner', 'commissioner@civic.gov', '+919000000002', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
-- Department Head (Level 2 - Water Dept)
('b1000000-0000-0000-0000-000000000003', 'Ramesh Kumar (Dept Head)', 'depthead.water@civic.gov', '+919000000003', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
-- Section Supervisor (Level 1 - Central Ward)
('b1000000-0000-0000-0000-000000000004', 'Anitha Devi (Supervisor)', 'supervisor.w1@civic.gov', '+919000000004', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
-- Field Officer (Level 0 - Central Ward)
('b1000000-0000-0000-0000-000000000005', 'Karthik Raja (Field Officer)', 'field.w1.water@civic.gov', '+919000000005', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
-- Demo Citizen
('b1000000-0000-0000-0000-000000000006', 'Sundar Pichai (Demo Citizen)', 'citizen@demo.com', '+919876543210', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'CITIZEN', false, true)
ON CONFLICT (id) DO NOTHING;

-- 3. SEED OFFICER PROFILES
INSERT INTO officers (id, user_id, department_id, ward_id, level, designation) VALUES
('e1000000-0000-0000-0000-000000000002', 'b1000000-0000-0000-0000-000000000002', 'd1000000-0000-0000-0000-000000000001', NULL, 3, 'Municipal Commissioner'),
('e1000000-0000-0000-0000-000000000003', 'b1000000-0000-0000-0000-000000000003', 'd1000000-0000-0000-0000-000000000001', NULL, 2, 'Head of Water Supply & Sewerage'),
('e1000000-0000-0000-0000-000000000004', 'b1000000-0000-0000-0000-000000000004', 'd1000000-0000-0000-0000-000000000001', 'f1000000-0000-0000-0000-000000000001', 1, 'Section Supervisor - Central Ward'),
('e1000000-0000-0000-0000-000000000005', 'b1000000-0000-0000-0000-000000000005', 'd1000000-0000-0000-0000-000000000001', 'f1000000-0000-0000-0000-000000000001', 0, 'Junior Engineer / Field Officer')
ON CONFLICT (id) DO NOTHING;

-- Link Department Head
UPDATE departments SET head_officer_id = 'e1000000-0000-0000-0000-000000000003'
WHERE id = 'd1000000-0000-0000-0000-000000000001';
