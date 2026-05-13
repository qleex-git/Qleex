-- Extend `otp_codes_type_check` with two new namespace values:
--   * `EMAIL_ADD`    — phone-OTP user attaches a fresh email to their account
--   * `EMAIL_CHANGE` — already-linked email is being swapped for a new one
--
-- Namespacing is the point: `OtpType.EMAIL` (login OTP) shares an `identifier`
-- (the email address) with the new flows but the per-(identifier × type) rate
-- limit must be independent — a user requesting a sign-in OTP must not also
-- exhaust the change-email OTP budget, and vice-versa. Same reasoning that
-- introduced `EMAIL_STAFF` in V4.
--
-- This is a CHECK extension only; no row data changes. Reversible by dropping
-- the constraint and re-adding the V4-shape (omitting the two new values).
-- See docs/plans/email-system.md §1.3.

ALTER TABLE otp_codes DROP CONSTRAINT otp_codes_type_check;
ALTER TABLE otp_codes ADD CONSTRAINT otp_codes_type_check
    CHECK (type = ANY (ARRAY['PHONE'::text, 'EMAIL'::text, 'TELEGRAM_LOGIN'::text, 'EMAIL_STAFF'::text, 'EMAIL_ADD'::text, 'EMAIL_CHANGE'::text]));
