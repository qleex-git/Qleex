-- Tier 2 #6 «Налоговая копилка» (safe half) — per-master НПД (налог на профессиональный доход)
-- settings. The reserve itself is COMPUTED on read from completed-booking revenue (no stored money,
-- no custody → no e-money licence); this table only holds the master's NPD opt-in + an optional
-- manual override of the remaining 10 000 ₽ tax deduction (налоговый вычет) taken from «Мой налог».
-- Inert until app.tax.enabled. One row per master (PK = master_id).
CREATE TABLE tax_profiles (
    master_id                   UUID PRIMARY KEY REFERENCES master_profiles(id) ON DELETE CASCADE,
    -- Is this master registered as самозанятый (НПД)? Off → the copilka panel shows an onboarding hint
    -- instead of an estimate. Default false so the table is inert for everyone until they opt in.
    npd_enabled                 BOOLEAN NOT NULL DEFAULT FALSE,
    -- Remaining 10 000 ₽ one-time tax deduction (налоговый вычет), in kopecks (≤ 1 000 000).
    -- NULL = derive it from year-to-date platform income (consumed at 1% of income); a non-null value
    -- is the master's authoritative remainder copied from «Мой налог» (handles off-platform income).
    deduction_remaining_kopecks BIGINT,
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_tax_deduction_range
        CHECK (deduction_remaining_kopecks IS NULL OR deduction_remaining_kopecks BETWEEN 0 AND 1000000)
);
