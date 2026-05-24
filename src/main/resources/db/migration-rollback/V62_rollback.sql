-- Rollback for V62__registration_pending_tokens.sql.
-- DESTRUCTIVE — two-stage registration is the default + only signup path,
-- so dropping this table breaks all new-user signups (live writes happen
-- on every signup). Only run if you've also reverted the AuthService /
-- frontend changes back to the pre-2026-05-23 strict-on-verify path.
DROP TABLE IF EXISTS registration_pending_tokens;
