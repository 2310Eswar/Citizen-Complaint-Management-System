-- ============================================================================
-- V902__dev_workflow_v2_seed.sql
-- DEV ONLY SEED: One active Department Head per department & extra Field Officers
-- across Chennai and Coimbatore wards. Never loaded under prod profile.
-- Password for all seeded dev accounts: DemoPass@2026
-- ============================================================================

-- 1. Ensure each of the 5 departments has 1 active Department Head (Level 2)
-- Solid Waste Management Head (d100...002)
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active)
SELECT 'b3000000-0000-0000-0000-000000000001', 'Priya Natarajan (Dept Head SWM)', 'depthead.waste@civic.gov', '+919000000201', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true
WHERE NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000002' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active)
SELECT 'e3000000-0000-0000-0000-000000000001', 'b3000000-0000-0000-0000-000000000001', 'd1000000-0000-0000-0000-000000000002', NULL, 2, 'Head of Solid Waste Management', true
WHERE EXISTS (SELECT 1 FROM users WHERE id = 'b3000000-0000-0000-0000-000000000001' AND is_active = TRUE)
  AND NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000002' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

-- Roads & Infrastructure Head (d100...003)
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active)
SELECT 'b3000000-0000-0000-0000-000000000002', 'Suresh Babu (Dept Head Roads)', 'depthead.roads@civic.gov', '+919000000202', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true
WHERE NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000003' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active)
SELECT 'e3000000-0000-0000-0000-000000000002', 'b3000000-0000-0000-0000-000000000002', 'd1000000-0000-0000-0000-000000000003', NULL, 2, 'Head of Roads & Infrastructure', true
WHERE EXISTS (SELECT 1 FROM users WHERE id = 'b3000000-0000-0000-0000-000000000002' AND is_active = TRUE)
  AND NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000003' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

-- Electrical & Street Lighting Head (d100...004)
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active)
SELECT 'b3000000-0000-0000-0000-000000000003', 'Lakshmi Narayanan (Dept Head Electrical)', 'depthead.elec@civic.gov', '+919000000203', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true
WHERE NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000004' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active)
SELECT 'e3000000-0000-0000-0000-000000000003', 'b3000000-0000-0000-0000-000000000003', 'd1000000-0000-0000-0000-000000000004', NULL, 2, 'Head of Electrical & Street Lighting', true
WHERE EXISTS (SELECT 1 FROM users WHERE id = 'b3000000-0000-0000-0000-000000000003' AND is_active = TRUE)
  AND NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000004' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

-- Health & Sanitation Head (d100...005)
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active)
SELECT 'b3000000-0000-0000-0000-000000000004', 'Dr. Meenakshi Sundaram (Dept Head Health)', 'depthead.health@civic.gov', '+919000000204', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true
WHERE NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000005' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active)
SELECT 'e3000000-0000-0000-0000-000000000004', 'b3000000-0000-0000-0000-000000000004', 'd1000000-0000-0000-0000-000000000005', NULL, 2, 'Head of Health & Sanitation', true
WHERE EXISTS (SELECT 1 FROM users WHERE id = 'b3000000-0000-0000-0000-000000000004' AND is_active = TRUE)
  AND NOT EXISTS (SELECT 1 FROM officers WHERE department_id = 'd1000000-0000-0000-0000-000000000005' AND level = 2 AND is_active = TRUE)
ON CONFLICT DO NOTHING;

-- Link active Department Head on every department row
UPDATE departments d
SET head_officer_id = (
    SELECT o.id FROM officers o
    WHERE o.department_id = d.id AND o.level = 2 AND o.is_active = TRUE
    ORDER BY o.id ASC LIMIT 1
)
WHERE d.head_officer_id IS NULL;

-- 2. Seed extra Field Officers (Level 0) across Chennai & Coimbatore wards
INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active) VALUES
('b3000000-0000-0000-0000-000000000010', 'Vikram Seth (Field Officer W2 Water)', 'field.w2.water@civic.gov', '+919000000210', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000011', 'Divya Bharathi (Field Officer W1 SWM)', 'field.w1.waste@civic.gov', '+919000000211', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000012', 'Aravind Swamy (Field Officer W1 Roads)', 'field.w1.roads@civic.gov', '+919000000212', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000013', 'Nithya Menon (Field Officer W1 Elec)', 'field.w1.elec@civic.gov', '+919000000213', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000014', 'Senthil Kumar (Field Officer W1 Health)', 'field.w1.health@civic.gov', '+919000000214', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000015', 'SAMPLE CBE Roads Field Officer (W102)', 'field.cbe102.roads@civic.gov', '+919000000215', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b3000000-0000-0000-0000-000000000016', 'SAMPLE CBE SWM Field Officer (W101)', 'field.cbe101.waste@civic.gov', '+919000000216', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active) VALUES
('e3000000-0000-0000-0000-000000000010', 'b3000000-0000-0000-0000-000000000010', 'd1000000-0000-0000-0000-000000000001', 'f1000000-0000-0000-0000-000000000002', 0, 'Junior Engineer / Water Ward 2', true),
('e3000000-0000-0000-0000-000000000011', 'b3000000-0000-0000-0000-000000000011', 'd1000000-0000-0000-0000-000000000002', 'f1000000-0000-0000-0000-000000000001', 0, 'Sanitation Field Inspector Ward 1', true),
('e3000000-0000-0000-0000-000000000012', 'b3000000-0000-0000-0000-000000000012', 'd1000000-0000-0000-0000-000000000003', 'f1000000-0000-0000-0000-000000000001', 0, 'Roads Field Engineer Ward 1', true),
('e3000000-0000-0000-0000-000000000013', 'b3000000-0000-0000-0000-000000000013', 'd1000000-0000-0000-0000-000000000004', 'f1000000-0000-0000-0000-000000000001', 0, 'Electrical Technician Ward 1', true),
('e3000000-0000-0000-0000-000000000014', 'b3000000-0000-0000-0000-000000000014', 'd1000000-0000-0000-0000-000000000005', 'f1000000-0000-0000-0000-000000000001', 0, 'Health & Hygiene Field Officer Ward 1', true),
('e3000000-0000-0000-0000-000000000015', 'b3000000-0000-0000-0000-000000000015', 'd1000000-0000-0000-0000-000000000003', 'f2000000-0000-0000-0000-000000000102', 0, 'SAMPLE CBE Roads Engineer (Ward 102)', true),
('e3000000-0000-0000-0000-000000000016', 'b3000000-0000-0000-0000-000000000016', 'd1000000-0000-0000-0000-000000000002', 'f2000000-0000-0000-0000-000000000101', 0, 'SAMPLE CBE SWM Inspector (Ward 101)', true)
ON CONFLICT DO NOTHING;
