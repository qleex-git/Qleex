-- T2.2 CalDAV calendar sync — FOUNDATION (data model only; no network/scheduler wired by the schema).
--
-- Inert until app.calendarsync.enabled is on. Two parts:
--   1. mark externally-synced time blocks so a PULL can upsert idempotently and never delete a
--      master's manually-created blocks.
--   2. a per-master external-calendar connection with the credential stored ENCRYPTED at rest and an
--      explicit 152-ФЗ PII-locality flag (client details may leave only to a RU-resident calendar).
--
-- (Numbered V54: an earlier V52 of this migration was lost to a concurrent worktree git op + V53 was
--  taken by a parallel session; V54 is the next free, sequential number.)

-- ── 1. master_time_blocks: distinguish manual vs externally-synced + idempotency keys ──
-- NOT NULL DEFAULT on an existing table is metadata-only in PG11+ (no rewrite); backfills existing
-- rows to MANUAL, which is correct (every block so far was hand-created).
ALTER TABLE public.master_time_blocks ADD COLUMN source text NOT NULL DEFAULT 'MANUAL';
ALTER TABLE public.master_time_blocks ADD COLUMN external_uid text;
ALTER TABLE public.master_time_blocks ADD COLUMN external_etag text;

ALTER TABLE public.master_time_blocks ADD CONSTRAINT chk_time_block_source
    CHECK (source IN ('MANUAL', 'EXTERNAL_SYNC'));

-- Fix a latent bug surfaced while building this: the baseline caps a block at 24h, but
-- TimeBlockService.MAX_DURATION is 30 days (the T1.5 "multi-day block" feature was silently
-- DB-rejected). Widen to match the service — also lets the CalDAV pull import a multi-day external
-- busy block / vacation as one row instead of failing the CHECK. (salon_master_time_blocks'
-- chk_smtb_max_duration is a separate table, left as-is — out of this feature's scope.)
ALTER TABLE public.master_time_blocks DROP CONSTRAINT chk_time_block_max_duration;
ALTER TABLE public.master_time_blocks ADD CONSTRAINT chk_time_block_max_duration
    CHECK ((ends_at - starts_at) <= interval '30 days');

-- One block per external event per master → the PULL upserts on (master_id, external_uid) instead of
-- inserting duplicates. Partial (only synced rows carry a UID). No CONCURRENTLY — Flyway runs the
-- migration in one transaction (baseline convention).
CREATE UNIQUE INDEX uq_time_block_external_uid
    ON public.master_time_blocks (master_id, external_uid)
    WHERE external_uid IS NOT NULL;

-- ── 2. calendar_sync_account: a master's connection to an external calendar ──
CREATE TABLE public.calendar_sync_account (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id        uuid NOT NULL REFERENCES public.master_profiles (id) ON DELETE CASCADE,
    -- which external system; drives the default PII-locality (see chk below + CalendarPiiPolicy).
    provider         text NOT NULL,
    -- 152-ФЗ: RU_RESIDENT calendars (Yandex 360 / self-hosted-RU) may receive client PII on push;
    -- FOREIGN (Apple iCloud / Google / unknown) receive only opaque «Занято» blocks. Denormalised
    -- from provider at connect-time so the push path reads one column + it's auditable.
    pii_locality     text NOT NULL,
    direction        text NOT NULL,
    -- CalDAV collection URL (Yandex/Apple/generic). Nullable: an API-based provider may not use it.
    caldav_url       text,
    username         text,
    -- App-password or OAuth refresh token, AES-GCM encrypted at rest (CalendarSyncEncryptionService).
    -- Stored as Base64(iv ++ ciphertext) in a plain text column, mirroring payout card/bank columns.
    secret_encrypted text NOT NULL,
    -- CalDAV sync-token for incremental REPORT (collection state); opaque to us.
    sync_token       text,
    status           text NOT NULL DEFAULT 'ACTIVE',
    last_synced_at   timestamptz,
    last_error       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT chk_calendar_sync_provider
        CHECK (provider IN ('YANDEX_360', 'APPLE_ICLOUD', 'GOOGLE', 'GENERIC_CALDAV')),
    CONSTRAINT chk_calendar_sync_pii_locality
        CHECK (pii_locality IN ('RU_RESIDENT', 'FOREIGN')),
    CONSTRAINT chk_calendar_sync_direction
        CHECK (direction IN ('PULL', 'PUSH', 'BOTH')),
    CONSTRAINT chk_calendar_sync_status
        CHECK (status IN ('ACTIVE', 'ERROR', 'DISABLED')),
    -- at most one connection per master per provider.
    CONSTRAINT uq_calendar_sync_master_provider UNIQUE (master_id, provider)
);

-- FK index (the unique (master_id, provider) already covers a master_id prefix scan, so no extra
-- standalone master_id index is needed — mirrors the baseline "every FK indexed, no redundant prefix").
