-- 0. Sanity check: fail fast if duplicates exist
DO $$
DECLARE dup_count INTEGER;
BEGIN
    SELECT COUNT(*) INTO dup_count FROM (
        SELECT provider, provider_user_id, COUNT(*)
        FROM user_auth_identities
        GROUP BY provider, provider_user_id
        HAVING COUNT(*) > 1
    ) dupes;
    IF dup_count > 0 THEN
        RAISE EXCEPTION 'Found % duplicate provider+provider_user_id pairs. Fix before migrating.', dup_count;
    END IF;
END $$;

-- 1. Account context on users
ALTER TABLE users ADD COLUMN account_context TEXT NOT NULL DEFAULT 'CLIENT'
    CHECK (account_context IN ('CLIENT', 'MASTER'));

-- 2. Account context on user_auth_identities + new unique constraint
ALTER TABLE user_auth_identities ADD COLUMN account_context TEXT NOT NULL DEFAULT 'CLIENT'
    CHECK (account_context IN ('CLIENT', 'MASTER'));

ALTER TABLE user_auth_identities
    DROP CONSTRAINT user_auth_identities_provider_provider_user_id_key;

ALTER TABLE user_auth_identities ADD CONSTRAINT uq_identity_provider_userid_context
    UNIQUE (provider, provider_user_id, account_context);
