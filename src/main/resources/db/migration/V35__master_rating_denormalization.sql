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
-- Refresh path — ReviewService updates these fields in the same
-- transaction as the review save, so the cache is consistent with
-- query results at every commit boundary.
--
-- NUMERIC(3,2) — values are 1.00..5.00, fits easily. Avoids float
-- precision drift when the cache is compared against a future recompute.

ALTER TABLE master_profiles
  ADD COLUMN avg_rating NUMERIC(3, 2),
  ADD COLUMN review_count INTEGER NOT NULL DEFAULT 0;

-- Backfill from current reviews. Single UPDATE … FROM with two
-- subqueries — Postgres plans both as index scans on
-- (reviews.master_id, moderation_status) when the partial index from
-- a future migration lands; for now a sequential scan over reviews is
-- fine on the current data volume.
UPDATE master_profiles mp
   SET avg_rating   = stats.avg_rating,
       review_count = stats.review_count
  FROM (
    SELECT m.id AS master_id,
           (
             SELECT AVG(r.rating)::NUMERIC(3, 2)
               FROM reviews r
              WHERE r.master_id = m.id
                AND r.moderation_status = 'APPROVED'
           ) AS avg_rating,
           (
             SELECT COUNT(*)::INTEGER
               FROM reviews r
              WHERE r.master_id = m.id
           ) AS review_count
      FROM master_profiles m
  ) AS stats
 WHERE mp.id = stats.master_id;
