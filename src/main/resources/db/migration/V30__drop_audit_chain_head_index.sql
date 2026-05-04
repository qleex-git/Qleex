-- F20: drop the dead `idx_audit_events_chain_head (created_at DESC, id DESC)`.
--
-- V25 created this index to back the trigger's head-scan
-- `ORDER BY created_at DESC, id DESC LIMIT 1`. V26 superseded that with
-- `seq_num` as the canonical strict-total-order key and added
-- `idx_audit_events_seq_num (seq_num DESC)` as the new backing index.
--
-- After the F10 follow-up commit (`AuditHashSealScheduler` now uses
-- `findFirstByOrderBySeqNumDesc()`), no production query selects rows
-- ordered by `(created_at DESC, id DESC)` from `audit_events`. The old
-- index is pure write-amplification on every INSERT (which is every
-- audit-logged action — auth, payment, ban, etc.).
--
-- DROP INDEX takes an `AccessExclusiveLock` for the duration of the drop;
-- on `audit_events` this is fast (catalog-only operation, no relation
-- rewrite). For tables expected to grow past ~5M rows operators should
-- run `DROP INDEX CONCURRENTLY` from a separate maintenance migration —
-- documented in `V26__audit_log_optimisations.sql` header.

DROP INDEX IF EXISTS idx_audit_events_chain_head;
