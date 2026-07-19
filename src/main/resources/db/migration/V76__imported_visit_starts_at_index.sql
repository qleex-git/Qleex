-- Phase 4 review follow-up. The "take your whole history with you" export orders the UNION of
-- completed bookings and imported visits by date and takes the newest N. `bookings` already has a
-- compatible (master_id, starts_at) index, but `imported_visit` had only (master_id, client_id) —
-- so its branch of the UNION had to be fully materialised and sorted before the LIMIT could apply.
--
-- Harmless today (few imported visits), but bulk visit-history import is exactly the feature that
-- makes this table grow.
CREATE INDEX IF NOT EXISTS idx_imported_visit_master_starts
    ON imported_visit (master_id, starts_at DESC);
