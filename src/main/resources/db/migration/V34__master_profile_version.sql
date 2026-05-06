-- V34 — optimistic locking on master_profiles.
--
-- Why
--   Two reviewers flagged that admin write paths (changePlatformFee /
--   changeFeePromotion / toggleFeatured / portfolio moderation / status flips)
--   all do read-mutate-save with no version check. Two admins editing the same
--   master at the same time silently last-write-wins, which is a real risk now
--   that the new fee-promotion endpoint makes simultaneous edits more likely
--   (one admin extending a promo, another setting the post-promo rate).
--
--   `@Version BIGINT NOT NULL DEFAULT 0` lets Hibernate detect the conflict
--   and raise ObjectOptimisticLockingFailureException, which the global
--   exception handler maps to HTTP 409 — the second writer is told to refetch
--   instead of overwriting.
--
-- Lock posture
--   ADD COLUMN with NOT NULL DEFAULT is metadata-only on Postgres 11+ for
--   non-volatile defaults (a literal `0` qualifies). No table rewrite, no
--   long lock — same posture as V33's nullable additions.

ALTER TABLE master_profiles
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

COMMENT ON COLUMN master_profiles.version IS
    'Optimistic-locking counter managed by JPA @Version. Hibernate increments on every UPDATE; concurrent writers see a mismatch and the second commit fails fast with ObjectOptimisticLockingFailureException → HTTP 409.';
