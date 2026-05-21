-- Wave 2c — manual rollback for V58 outbox_handler_runs.
--
-- Not auto-applied by Flyway. Operator runs this only if Wave 2c is
-- being reverted in prod (e.g. the feature flag flip exposed an
-- unforeseen partial-success regression).
--
-- Safe to run: dropping the table loses dedup state, but with the
-- feature flag `app.outbox.per-handler-processing.enabled` flipped back
-- to false the OutboxProcessingService all-or-nothing path doesn't read
-- or write this table.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

DROP TABLE IF EXISTS outbox_handler_runs;
