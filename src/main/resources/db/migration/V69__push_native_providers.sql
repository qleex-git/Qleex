-- V69: widen push_endpoints.provider CHECK to allow native push transports.
--
-- Adds RUSTORE (RuStore Push — primary Android transport in RF, works without
-- Google Play Services) and HMS (Huawei Push Kit — for AppGallery builds)
-- alongside the existing WEB_PUSH / APNS / FCM. The platform CHECK already
-- permits WEB/IOS/ANDROID (V1 baseline), so no platform change is needed.
--
-- Purely additive: it only widens the allowed set, so every existing row stays
-- valid. Reversible by re-narrowing the CHECK back to {WEB_PUSH, APNS, FCM}
-- (safe only once no RUSTORE/HMS rows exist). DDL is transactional in Postgres,
-- so the drop+add is atomic within this migration.
--
-- NOTE: iOS(APNS) and Android(FCM) needed NO migration — they were already in
-- the baseline CHECK. Only the two RF/Huawei transports are new here.

ALTER TABLE push_endpoints
    DROP CONSTRAINT push_endpoints_provider_check;

ALTER TABLE push_endpoints
    ADD CONSTRAINT push_endpoints_provider_check
    CHECK (provider = ANY (ARRAY['WEB_PUSH'::text, 'APNS'::text, 'FCM'::text, 'RUSTORE'::text, 'HMS'::text]));
