-- DEV ONLY SEED: Sample Coimbatore Wards and Officers (never loaded in prod).

-- 1. SAMPLE COIMBATORE WARDS (101-104)
INSERT INTO wards (id, ward_number, name, boundary, area_sq_km) VALUES
(
    'f2000000-0000-0000-0000-000000000101',
    101,
    'SAMPLE Coimbatore - RS Puram',
    ST_Multi(ST_GeomFromText('POLYGON((76.9200 10.9900, 76.9600 10.9900, 76.9600 11.0300, 76.9200 11.0300, 76.9200 10.9900))', 4326)),
    19.40
),
(
    'f2000000-0000-0000-0000-000000000102',
    102,
    'SAMPLE Coimbatore - Gandhipuram',
    ST_Multi(ST_GeomFromText('POLYGON((76.9600 10.9900, 77.0000 10.9900, 77.0000 11.0300, 76.9600 11.0300, 76.9600 10.9900))', 4326)),
    19.40
),
(
    'f2000000-0000-0000-0000-000000000103',
    103,
    'SAMPLE Coimbatore - Peelamedu',
    ST_Multi(ST_GeomFromText('POLYGON((77.0000 11.0000, 77.0500 11.0000, 77.0500 11.0500, 77.0000 11.0500, 77.0000 11.0000))', 4326)),
    30.30
),
(
    'f2000000-0000-0000-0000-000000000104',
    104,
    'SAMPLE Coimbatore - Singanallur',
    ST_Multi(ST_GeomFromText('POLYGON((77.0000 10.9600, 77.0500 10.9600, 77.0500 11.0000, 77.0000 11.0000, 77.0000 10.9600))', 4326)),
    24.20
)
ON CONFLICT (id) DO NOTHING;

-- 2. SAMPLE COIMBATORE OFFICER USERS (L0-L3, @civic.gov skipped by mail skip-domains)
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active) VALUES
('b2000000-0000-0000-0000-000000000101', 'SAMPLE CBE Field Officer (L0)', 'field.cbe101.water@civic.gov', '+919000000101', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b2000000-0000-0000-0000-000000000102', 'SAMPLE CBE Supervisor (L1)', 'supervisor.cbe101@civic.gov', '+919000000102', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b2000000-0000-0000-0000-000000000103', 'SAMPLE CBE Dept Head (L2)', 'depthead.cbe.water@civic.gov', '+919000000103', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b2000000-0000-0000-0000-000000000104', 'SAMPLE CBE Commissioner (L3)', 'commissioner.cbe@civic.gov', '+919000000104', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true)
ON CONFLICT (id) DO NOTHING;

-- 3. SAMPLE COIMBATORE OFFICER PROFILES (Water Dept)
INSERT INTO officers (id, user_id, department_id, ward_id, level, designation) VALUES
('e2000000-0000-0000-0000-000000000101', 'b2000000-0000-0000-0000-000000000101', 'd1000000-0000-0000-0000-000000000001', 'f2000000-0000-0000-0000-000000000101', 0, 'SAMPLE Field Engineer (Coimbatore)'),
('e2000000-0000-0000-0000-000000000102', 'b2000000-0000-0000-0000-000000000102', 'd1000000-0000-0000-0000-000000000001', 'f2000000-0000-0000-0000-000000000101', 1, 'SAMPLE Ward Supervisor (Coimbatore)'),
('e2000000-0000-0000-0000-000000000103', 'b2000000-0000-0000-0000-000000000103', 'd1000000-0000-0000-0000-000000000001', NULL, 2, 'SAMPLE Department Head (Coimbatore)'),
('e2000000-0000-0000-0000-000000000104', 'b2000000-0000-0000-0000-000000000104', 'd1000000-0000-0000-0000-000000000001', NULL, 3, 'SAMPLE Municipal Commissioner (Coimbatore)')
ON CONFLICT (id) DO NOTHING;
