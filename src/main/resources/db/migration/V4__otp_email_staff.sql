ALTER TABLE otp_codes DROP CONSTRAINT otp_codes_type_check;
ALTER TABLE otp_codes ADD CONSTRAINT otp_codes_type_check
    CHECK (type = ANY (ARRAY['PHONE'::text, 'EMAIL'::text, 'TELEGRAM_LOGIN'::text, 'EMAIL_STAFF'::text]));
