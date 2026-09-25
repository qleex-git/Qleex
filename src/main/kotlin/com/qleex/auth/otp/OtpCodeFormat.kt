package com.qleex.auth.otp

/**
 * Wire format of an OTP code, shared by [OtpCodeService] (the `app.auth.otp.code-length`
 * boot check) and every request DTO that carries a code (`@field:Pattern`).
 *
 * One source for both: request DTOs used to hard-code `\d{6}` next to a length that is
 * configurable — changing the config would have made those forms reject every valid
 * code — while the sign-in DTOs had no bound at all.
 */
const val OTP_CODE_MIN_LENGTH = 4
const val OTP_CODE_MAX_LENGTH = 8
const val OTP_CODE_REGEX = "\\d{$OTP_CODE_MIN_LENGTH,$OTP_CODE_MAX_LENGTH}"
const val OTP_CODE_MESSAGE = "Code must be $OTP_CODE_MIN_LENGTH–$OTP_CODE_MAX_LENGTH digits"
