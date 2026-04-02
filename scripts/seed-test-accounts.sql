-- =============================================================================
-- Test accounts for local/e2e development ONLY.
-- Run: docker exec -i qleex-postgres psql -U qleex -d qleex < scripts/seed-test-accounts.sql
--
-- OTP code for all +7999* phones and *@qleex.local emails: 000000 (local) / 123456 (e2e)
-- =============================================================================

-- ── CLIENT ───────────────────────────────────────────────────────────────────
-- Phone: +79990000001  |  Email: client@qleex.local
INSERT INTO users (id, role, name, account_context) VALUES
  ('d0000001-0000-0000-0000-000000000001', 'CLIENT', 'Тест Клиент', 'CLIENT')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context) VALUES
  (gen_random_uuid(), 'd0000001-0000-0000-0000-000000000001', 'PHONE', '+79990000001', true, 'CLIENT'),
  (gen_random_uuid(), 'd0000001-0000-0000-0000-000000000001', 'EMAIL', 'client@qleex.local', true, 'CLIENT')
ON CONFLICT DO NOTHING;

-- ── MASTER (with profile) ────────────────────────────────────────────────────
-- Phone: +79990000002 (master context)
-- Already exists in seed-demo-masters.sql as Мария Козлова (+79991000002)
-- This is an extra dev-friendly number:
INSERT INTO users (id, role, name, account_context) VALUES
  ('d0000002-0000-0000-0000-000000000002', 'MASTER', 'Тест Мастер', 'MASTER')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context) VALUES
  (gen_random_uuid(), 'd0000002-0000-0000-0000-000000000002', 'PHONE', '+79990000002', true, 'MASTER'),
  (gen_random_uuid(), 'd0000002-0000-0000-0000-000000000002', 'EMAIL', 'master@qleex.local', true, 'MASTER')
ON CONFLICT DO NOTHING;

INSERT INTO master_profiles (id, user_id, display_name, city, city_id, timezone, bio, slug, is_active, cancellation_window_hours)
VALUES ('d0000002-0000-0000-0000-100000000002', 'd0000002-0000-0000-0000-000000000002', 'Тест Мастер', 'Екатеринбург', 'ekaterinburg', 'Asia/Yekaterinburg', 'Тестовый мастер для разработки', 'test-master-dev', true, 24)
ON CONFLICT (id) DO NOTHING;

INSERT INTO master_services (id, master_id, name, price_kopecks, duration_minutes, sort_order, is_active, category)
VALUES (gen_random_uuid(), 'd0000002-0000-0000-0000-100000000002', 'Тестовая услуга', 100000, 60, 0, true, 'OTHER');

INSERT INTO master_schedules (id, master_id, day_of_week, start_time, end_time)
SELECT gen_random_uuid(), 'd0000002-0000-0000-0000-100000000002'::uuid, d.day, '09:00'::time, '18:00'::time
FROM (VALUES ('MONDAY'),('TUESDAY'),('WEDNESDAY'),('THURSDAY'),('FRIDAY'),('SATURDAY')) AS d(day);

-- ── ADMIN ────────────────────────────────────────────────────────────────────
-- Phone: +79990000003  |  Email: admin@qleex.local
INSERT INTO users (id, role, name, account_context) VALUES
  ('d0000003-0000-0000-0000-000000000003', 'ADMIN', 'Тест Админ', 'CLIENT')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context) VALUES
  (gen_random_uuid(), 'd0000003-0000-0000-0000-000000000003', 'PHONE', '+79990000003', true, 'CLIENT'),
  (gen_random_uuid(), 'd0000003-0000-0000-0000-000000000003', 'EMAIL', 'admin@qleex.local', true, 'CLIENT')
ON CONFLICT DO NOTHING;

-- ── SUPPORT ──────────────────────────────────────────────────────────────────
-- Phone: +79990000004  |  Email: support@qleex.local
INSERT INTO users (id, role, name, account_context) VALUES
  ('d0000004-0000-0000-0000-000000000004', 'SUPPORT', 'Тест Саппорт', 'CLIENT')
ON CONFLICT (id) DO NOTHING;

INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context) VALUES
  (gen_random_uuid(), 'd0000004-0000-0000-0000-000000000004', 'PHONE', '+79990000004', true, 'CLIENT'),
  (gen_random_uuid(), 'd0000004-0000-0000-0000-000000000004', 'EMAIL', 'support@qleex.local', true, 'CLIENT')
ON CONFLICT DO NOTHING;

-- ═════════════════════════════════════════════════════════════════════════════
-- CHEAT SHEET:
-- ─────────────────────────────────────────────────────────────────────────────
--  Role     │ Phone         │ Email               │ OTP    │ URL
-- ──────────┼───────────────┼─────────────────────┼────────┼──────────────────
--  CLIENT   │ +79990000001  │ client@qleex.local  │ 000000 │ localhost:3000
--  MASTER   │ +79990000002  │ master@qleex.local  │ 000000 │ master.localhost:3000
--  ADMIN    │ +79990000003  │ admin@qleex.local   │ 000000 │ admin.localhost:3000
--  SUPPORT  │ +79990000004  │ support@qleex.local │ 000000 │ support.localhost:3000
-- ─────────────────────────────────────────────────────────────────────────────
--  Demo masters (from seed-demo-masters.sql):
--  Анна Волкова  │ +79991000001 │ OTP 000000 │ master.localhost:3000
--  Мария Козлова │ +79991000002 │ OTP 000000 │ master.localhost:3000
-- ═════════════════════════════════════════════════════════════════════════════
