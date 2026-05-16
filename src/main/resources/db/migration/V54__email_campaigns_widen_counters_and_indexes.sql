-- PR-§11.5 final audit — three follow-up items from kotlin / database /
-- security review rounds that were deferred past the initial B3c commit.
--
-- 1. Widen audience_size / delivered_count / bounce_count / complaint_count
--    on email_campaigns from INT to BIGINT, and attempt_count on
--    email_campaign_sends from INT to BIGINT.
--    Rationale: project-wide convention is Long-first for any column that
--    could grow large (feedback_money_long_not_int.md — Int caps at 2.1B
--    and we cap audience at 10k today, but consistency with adjacent
--    Long-typed counters in the rest of the codebase matters more than
--    the per-table reasonableness. Cheap to do now while tables are still
--    empty; expensive online migration later under contention.
--
-- 2. Add a partial composite index on user_auth_identities (user_id, provider)
--    WHERE provider = 'EMAIL'.
--    Rationale: AudienceQueryService's suppression-join scans
--    user_auth_identities by user_id then filters `provider = 'EMAIL'` —
--    pulling in PHONE / TELEGRAM / GOOGLE / APPLE rows per user before
--    discarding them. At 50k users × 3 avg providers = 150k rows scanned
--    vs 50k needed. The partial form is the smallest possible and matches
--    the query's filter exactly.
--
-- 3. `email_campaigns.id` and `email_campaign_sends.id` SET DEFAULT
--    gen_random_uuid() — align with V1 convention (every other UUID PK
--    has this default). The application always supplies the UUID today
--    so the absence didn't bite, but ad-hoc DB INSERTs (e.g. seeding,
--    diagnostic queries) would fail without it.

-- 1. Widen counters
ALTER TABLE email_campaigns
    ALTER COLUMN audience_size TYPE BIGINT,
    ALTER COLUMN delivered_count TYPE BIGINT,
    ALTER COLUMN bounce_count TYPE BIGINT,
    ALTER COLUMN complaint_count TYPE BIGINT;

ALTER TABLE email_campaign_sends
    ALTER COLUMN attempt_count TYPE BIGINT;

-- 2. Partial composite index for the audience-query suppression join.
CREATE INDEX IF NOT EXISTS idx_user_auth_identities_email_partial
    ON user_auth_identities (user_id)
    WHERE provider = 'EMAIL';

-- 3. Default UUID generation on the campaign tables — convention alignment.
ALTER TABLE email_campaigns ALTER COLUMN id SET DEFAULT gen_random_uuid();
ALTER TABLE email_campaign_sends ALTER COLUMN id SET DEFAULT gen_random_uuid();
