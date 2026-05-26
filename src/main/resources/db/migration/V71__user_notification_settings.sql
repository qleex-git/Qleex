-- Stage 5 — user-level notification settings (quiet hours).
--
-- Why a NEW table (not ALTER `user_notification_preferences`):
--   `user_notification_preferences` has grain (user_id, channel) — UQ
--   confirmed in V1__init.sql:1415. Putting quiet-hours columns on that
--   table would denormalize across 3 rows per user (EMAIL / SMS / PUSH)
--   with no authoritative source and an update anomaly (change tz, must
--   atomically update 3 rows or drift). User-level settings live on a
--   user-level row — that's this table.
--
-- Atomic CHECK: all three quiet-hours columns are NULL together (no
-- quiet hours set) or all three are NOT NULL together (set). Partial
-- state is invalid by construction; the service layer also validates
-- before writing.
--
-- Time zone: stored as IANA tz id (e.g. "Europe/Moscow"), validated by
-- `ZoneId.of(...)` at the service layer. PostgreSQL's TEXT is large
-- enough; we do not store the offset because DST means the offset
-- changes within a year.
--
-- Designed to host any future user-level notification setting (digest
-- frequency, mute-during-vacation, etc.) — additive without smearing
-- across per-channel rows. See docs/plans/snazzy-swinging-river.md
-- Stage 5.

CREATE TABLE user_notification_settings (
    user_id           uuid                     PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    quiet_hours_start time                     NULL,
    quiet_hours_end   time                     NULL,
    quiet_hours_tz    text                     NULL,
    created_at        timestamp with time zone NOT NULL DEFAULT now(),
    updated_at        timestamp with time zone NOT NULL DEFAULT now(),
    CONSTRAINT user_notification_settings_quiet_hours_atomic_chk CHECK (
        (quiet_hours_start IS NULL AND quiet_hours_end IS NULL AND quiet_hours_tz IS NULL)
        OR
        (quiet_hours_start IS NOT NULL AND quiet_hours_end IS NOT NULL AND quiet_hours_tz IS NOT NULL)
    )
);
