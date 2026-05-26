-- Stage 5 review LOW closure: defensive length cap on
-- user_notification_settings.quiet_hours_tz.
--
-- IANA tz IDs are bounded ~35 chars in practice (longest reported by
-- tzdata: "America/Argentina/ComodRivadavia" = 32). 64 leaves headroom
-- for future zone additions while blocking abusive blob inserts that
-- would bypass the ZoneId.of() validation at the service layer (e.g.
-- direct DML, a future migration that touches the column).
--
-- Added as a separate migration (not folded into V71) because V71
-- ships in the same branch as this fix and may already be applied to
-- dev / CI environments — Flyway would reject a checksum change on
-- the already-applied V71.

ALTER TABLE user_notification_settings
    ADD CONSTRAINT user_notification_settings_quiet_hours_tz_length_chk CHECK (
        quiet_hours_tz IS NULL OR char_length(quiet_hours_tz) <= 64
    );
