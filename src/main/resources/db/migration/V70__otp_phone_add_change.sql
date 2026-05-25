-- Extend `otp_codes_type_check` with two new namespace values:
--   * `PHONE_ADD`    — email-OTP user attaches a fresh phone to their account
--   * `PHONE_CHANGE` — already-linked phone is being swapped for a new one
--
-- Namespacing is the point: `OtpType.PHONE` (login OTP) shares an `identifier`
-- (the phone number) with the new flows but the per-(identifier × type) rate
-- limit must be independent — a user requesting a sign-in OTP must not also
-- exhaust the change-phone OTP budget, and vice-versa. Same reasoning that
-- introduced `EMAIL_STAFF` in V4 and `EMAIL_ADD` / `EMAIL_CHANGE` in V50.
--
-- This is a CHECK extension only; no row data changes. Reversible by dropping
-- the constraint and re-adding the V50-shape (omitting the two new values).
-- See docs/plans/snazzy-swinging-river.md Stage 3.

ALTER TABLE otp_codes DROP CONSTRAINT otp_codes_type_check;
ALTER TABLE otp_codes ADD CONSTRAINT otp_codes_type_check
    CHECK (type = ANY (ARRAY[
        'PHONE'::text,
        'EMAIL'::text,
        'TELEGRAM_LOGIN'::text,
        'EMAIL_STAFF'::text,
        'EMAIL_ADD'::text,
        'EMAIL_CHANGE'::text,
        'PHONE_ADD'::text,
        'PHONE_CHANGE'::text
    ]));
