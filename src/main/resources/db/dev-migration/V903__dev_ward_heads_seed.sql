-- ============================================================================
-- V903__dev_ward_heads_seed.sql
-- DEV ONLY SEED: Ensure active Ward Heads (Level 1) exist across all 5 departments
-- so Department Heads can delegate manually to Ward Heads in every department.
-- Password for all seeded dev accounts: DemoPass@2026
-- ============================================================================

INSERT INTO users (id, full_name, email, mobile, password_hash, role, must_change_password, is_active) VALUES
('b4000000-0000-0000-0000-000000000001', 'Kavitha Murugan (Ward 1 Head SWM)', 'wardhead.w1.waste@civic.gov', '+919000000301', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b4000000-0000-0000-0000-000000000002', 'Rajesh Khanna (Ward 1 Head Roads)', 'wardhead.w1.roads@civic.gov', '+919000000302', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b4000000-0000-0000-0000-000000000003', 'Deepak Krishnan (Ward 1 Head Electrical)', 'wardhead.w1.elec@civic.gov', '+919000000303', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b4000000-0000-0000-0000-000000000004', 'Dr. Revathi Subramanian (Ward 1 Head Health)', 'wardhead.w1.health@civic.gov', '+919000000304', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b4000000-0000-0000-0000-000000000005', 'SAMPLE CBE Ward 102 Head (Roads)', 'wardhead.cbe102.roads@civic.gov', '+919000000305', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true),
('b4000000-0000-0000-0000-000000000006', 'SAMPLE CBE Ward 101 Head (SWM)', 'wardhead.cbe101.waste@civic.gov', '+919000000306', '$2a$12$1DwyQTQUwF4jpow4S6xpe.epf/MKzocqBX3PWLrPJp0JMy2qSMqsG', 'OFFICER', false, true)
ON CONFLICT DO NOTHING;

INSERT INTO officers (id, user_id, department_id, ward_id, level, designation, is_active) VALUES
('e4000000-0000-0000-0000-000000000001', 'b4000000-0000-0000-0000-000000000001', 'd1000000-0000-0000-0000-000000000002', 'f1000000-0000-0000-0000-000000000001', 1, 'Ward Head - Central Ward (SWM)', true),
('e4000000-0000-0000-0000-000000000002', 'b4000000-0000-0000-0000-000000000002', 'd1000000-0000-0000-0000-000000000003', 'f1000000-0000-0000-0000-000000000001', 1, 'Ward Head - Central Ward (Roads)', true),
('e4000000-0000-0000-0000-000000000003', 'b4000000-0000-0000-0000-000000000003', 'd1000000-0000-0000-0000-000000000004', 'f1000000-0000-0000-0000-000000000001', 1, 'Ward Head - Central Ward (Electrical)', true),
('e4000000-0000-0000-0000-000000000004', 'b4000000-0000-0000-0000-000000000004', 'd1000000-0000-0000-0000-000000000005', 'f1000000-0000-0000-0000-000000000001', 1, 'Ward Head - Central Ward (Health)', true),
('e4000000-0000-0000-0000-000000000005', 'b4000000-0000-0000-0000-000000000005', 'd1000000-0000-0000-0000-000000000003', 'f2000000-0000-0000-0000-000000000102', 1, 'SAMPLE CBE Ward Head - Gandhipuram (Roads)', true),
('e4000000-0000-0000-0000-000000000006', 'b4000000-0000-0000-0000-000000000006', 'd1000000-0000-0000-0000-000000000002', 'f2000000-0000-0000-0000-000000000101', 1, 'SAMPLE CBE Ward Head - RS Puram (SWM)', true)
ON CONFLICT DO NOTHING;
