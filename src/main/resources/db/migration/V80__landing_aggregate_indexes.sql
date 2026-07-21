-- SEO landing aggregates (LandingAggregateRepository) — public, unauthenticated,
-- crawler-hit endpoints. Every city × every category is a URL, so these queries
-- must never seq-scan master_profiles.
--
-- 1) lower(city). The baseline's idx_master_profiles_city is on the RAW column,
--    so it cannot serve `lower(mp.city) = lower(:city)`. That predicate is not new
--    to the landings: the existing /api/v1/public/cities count
--    (countByIsActiveTrueAndCityIgnoreCaseAndModerationStatusAndUser_Status) is a
--    Spring Data `IgnoreCase` derived query, which Hibernate renders as
--    `lower(city) = lower(?)` — i.e. that endpoint has been seq-scanning too, on a
--    page that loops over EVERY registry city per request. This functional index
--    fixes both. Partial on the two cheap, highly selective visibility columns
--    (is_active, moderation_status) so the index only holds publicly visible rows;
--    the user-status and tax-status legs of the predicate stay as heap rechecks
--    because they live on `users` / are toggled per-master.
CREATE INDEX idx_master_profiles_city_lower_visible
    ON master_profiles (lower(city))
    WHERE is_active = true AND moderation_status = 'APPROVED';

-- 2) master_services (category, master_id, price_kopecks). The aggregates need
--    price_kopecks alongside the (category, master_id) keys for the MIN /
--    percentile_cont, and the EXISTS-by-category probe needs the same leading
--    columns. Appending price_kopecks makes the nationwide-category aggregate
--    index-only instead of a heap fetch per service row.
--
--    The baseline's idx_master_services_category_active is (category, master_id)
--    with an IDENTICAL predicate — a strict prefix of this one, therefore fully
--    redundant once this exists. Dropped per the repo's own DB-hardening rule
--    (see the "−20 избыточных индексов — каждый строгий префикс покрывающего"
--    pass in docs/runbooks/migration-squash.md); keeping both would pay double
--    write amplification on every service create/update for zero read benefit.
CREATE INDEX idx_master_services_category_master_price
    ON master_services (category, master_id, price_kopecks)
    WHERE is_active = true AND category IS NOT NULL;

DROP INDEX IF EXISTS idx_master_services_category_active;

-- Non-concurrent CREATE/DROP INDEX: the prod DB is not yet bootstrapped (no data
-- to lock) — consistent with the V1 baseline's index policy and with Flyway
-- running each migration in a single transaction.
