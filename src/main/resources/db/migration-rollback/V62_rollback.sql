-- Rollback for V62__registration_pending_tokens.sql
-- Safe to run as long as app.auth.split-consent.enabled=false (no live writes).
DROP TABLE IF EXISTS registration_pending_tokens;
