-- ─── Denormalize avg_rating + review_count on master_profiles ────────
--
-- B-BE-H2 / F30 — BookingReadEnrichmentService.assembleDto previously
-- fell back to `reviewRepository.averageRatingByMasterId` and
-- `countByMasterId` per booking when callers didn't pre-fetch ratings.
-- Single-booking paths (admin booking detail, salon-master detail,
-- post-action redirects) hit the DB twice per call. Caching the
-- aggregate on the master entity removes those queries entirely.
--
-- Semantics preserved (matches existing query behavior):
--   avg_rating   = AVG(rating) over APPROVED reviews. NULL when none.
--   review_count = COUNT(*) over ALL reviews (any moderation status).
--                  Matches `countByMasterId` Spring Data derived method,
--                  which is used by MasterBadgeService for the badge.
--
-- Refresh path — ReviewService.refreshMasterRatingCache calls
-- masterProfileRepository.refreshRatingCache (native UPDATE that bypasses
-- @Version) inside the same @Transactional as the review save, so the
-- cache is consistent with query results at every commit boundary.
--
-- NUMERIC(3,2) — values are 1.00..5.00, fits easily. Avoids float
-- precision drift when the cache is compared against a future recompute.

ALTER TABLE master_profiles
  ADD COLUMN avg_rating NUMERIC(3, 2),
  ADD COLUMN review_count INTEGER NOT NULL DEFAULT 0;

-- Backfill in a single GROUP BY pass over reviews. The original draft used
-- correlated subqueries (O(masters × reviews)); the CTE form below is
-- O(reviews) regardless of master count and avoids the per-row
-- recomputation Postgres would otherwise have to plan around. Masters
-- with no reviews don't appear in `stats` and keep their column defaults
-- (avg_rating = NULL, review_count = 0).
WITH stats AS (
    SELECT master_id,
           AVG(rating) FILTER (WHERE moderation_status = 'APPROVED')::NUMERIC(3, 2) AS avg_rating,
           COUNT(*)::INTEGER AS review_count
      FROM reviews
     GROUP BY master_id
)
UPDATE master_profiles mp
   SET avg_rating   = stats.avg_rating,
       review_count = stats.review_count
  FROM stats
 WHERE mp.id = stats.master_id;
