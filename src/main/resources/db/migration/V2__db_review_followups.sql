-- V2 — DB review follow-ups (2026-06-08). No live bugs; volatility-marker + index
-- hygiene from the full schema review. All target tables are EMPTY at write time,
-- so index builds are instant (no lock/rebuild concern). Items deliberately NOT
-- included — they need app-semantics / role-split analysis, see
-- memory/db-review-deferred-2026-06-08: campaign-dedup unique (M1), outbox
-- aggregate index (M2), audit-trigger lock_timeout (H5), RLS role-split (C2).

-- ── C1: canonical_audit_payload volatility marker (IMMUTABLE → STABLE) ────────
-- The function calls timezone('UTC', timestamptz) (via AT TIME ZONE), which PG
-- classifies STABLE, so IMMUTABLE was technically over-restrictive. The body is
-- BYTE-FOR-BYTE IDENTICAL to V1 — the audit hash output is unchanged and the
-- chain stays valid; ONLY the marker changes. The function is used solely inside
-- the (VOLATILE) audit hash-chain trigger — never in an index / CHECK / generated
-- column — so STABLE is safe. (The format string is purely numeric, so there is
-- no lc_time dependency either way.)
CREATE OR REPLACE FUNCTION public.canonical_audit_payload(p_id uuid, p_created_at timestamp with time zone, p_actor_id uuid, p_action text, p_metadata jsonb, p_prev_hash text) RETURNS text
    LANGUAGE sql STABLE
    SET search_path TO 'public', 'pg_temp'
    AS $$
  SELECT
    COALESCE(p_id::text, '') ||
    COALESCE(to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), '') ||
    COALESCE(p_actor_id::text, '') ||
    COALESCE(p_action, '') ||
    COALESCE(p_metadata::text, '') ||
    COALESCE(p_prev_hash, '');
$$;

-- ── H1: drop redundant index ─────────────────────────────────────────────────
-- idx_notif_delivery_pending = (next_retry_at) WHERE status='PENDING' AND
-- next_retry_at IS NOT NULL — a STRICT SUPERSET of idx_notification_deliveries_
-- retryable (identical, plus `attempts < max_attempts`). The ONLY retry query
-- (NotificationDeliveryRepository.findRetryable) carries the attempts filter and
-- uses `retryable`; verified no query uses the broad predicate. Drop the dead one.
DROP INDEX IF EXISTS public.idx_notif_delivery_pending;

-- ── H2/H3/H4: full FK-coverage indexes ───────────────────────────────────────
-- These FK columns currently have only PARTIAL (status-gated) indexes, which do
-- not cover the FK referential-check or all-status (historical/admin) lookups.
-- Completes the "every FK is indexed" invariant.
CREATE INDEX IF NOT EXISTS idx_spm_user_id
    ON public.saved_payment_methods USING btree (user_id);
CREATE INDEX IF NOT EXISTS idx_push_endpoints_user_id
    ON public.push_endpoints USING btree (user_id);
CREATE INDEX IF NOT EXISTS idx_waitlist_entries_client_id
    ON public.waitlist_entries USING btree (client_id);
