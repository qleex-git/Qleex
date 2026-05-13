-- Standardise the webhook_events.source CHECK constraint name to match the
-- {table}_{column}_check Postgres-default convention used by every other
-- CHECK on the schema (payments_provider_check, payouts_provider_check,
-- master_profiles_geo_source_check, etc.). V1 named it `chk_webhook_source`
-- which is an outlier — FlywayMigrationIntegrationTest's cross-table
-- consistency assertion expects the standard form and was the canary that
-- surfaced this drift (2026-05-13).
--
-- No-op for any constraint already named correctly (idempotent via the
-- IF EXISTS-less RENAME — Postgres errors loudly if the source name doesn't
-- exist, which is the desired behaviour: failing the migration draws ops'
-- attention rather than silently leaving the drift in place).

ALTER TABLE public.webhook_events
    RENAME CONSTRAINT chk_webhook_source TO webhook_events_source_check;
