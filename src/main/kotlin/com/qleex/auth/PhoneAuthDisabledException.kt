package com.qleex.auth

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode

/**
 * Thrown when a phone-OTP endpoint is called while `app.auth.phone.enabled=false`.
 * Extends [NotFoundException] so [GlobalExceptionHandler] maps it to HTTP 404 with
 * the generic `NOT_FOUND` error code — response shape is indistinguishable from a
 * regular 404, so curl probes cannot enumerate the disabled-vs-missing distinction.
 *
 * The disabled-hit metric + audit event are recorded at the call site (controller)
 * before this throws — see `AuthController.recordPhoneAuthDisabledHit`.
 */
class PhoneAuthDisabledException : NotFoundException(
    message = "Not found",
    errorCode = ErrorCode.NOT_FOUND,
)
