-- Registration-channel attribution + cohort-query acceleration.
--
-- Two genuine top-tier gaps on top of the already-solid created_at capture:
--
--  (1) idx_users_created_at — cohort / retention analytics (see
--      analytics/query/CohortQueries.kt) range-scan users.created_at by signup
--      month. An index turns those full-table scans into range scans.
--
--  (2) registration_provider — denormalized signup-channel attribution captured
--      ONCE at first auth (what Stripe et al. do): answer "what channel did this
--      user sign up through?" without joining user_auth_identities and finding the
--      earliest row. Immutable post-set (registration channel never changes).
--      Nullable: backfilled below for existing rows; new rows set it at creation.

-- (1) Cohort/retention range-scan index.
CREATE INDEX idx_users_created_at ON users (created_at);

-- (2) Denormalized registration channel. CHECK mirrors the AuthProvider enum
--     (PHONE, EMAIL, TELEGRAM, GOOGLE, APPLE) — enum-as-TEXT convention.
ALTER TABLE users
    ADD COLUMN registration_provider VARCHAR(16)
        CHECK (registration_provider IN ('PHONE', 'EMAIL', 'TELEGRAM', 'GOOGLE', 'APPLE'));

-- Backfill existing rows from the EARLIEST linked identity (the signup channel).
UPDATE users u
SET registration_provider = sub.provider
FROM (
    SELECT DISTINCT ON (user_id) user_id, provider
    FROM user_auth_identities
    ORDER BY user_id, created_at ASC
) sub
WHERE sub.user_id = u.id
  AND u.registration_provider IS NULL;
