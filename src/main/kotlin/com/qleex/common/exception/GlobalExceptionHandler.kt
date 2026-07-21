package com.qleex.common.exception

import com.qleex.auth.ReAuthFailure
import com.qleex.auth.RefreshGraceConflictException
import com.qleex.auth.RefreshSurfaceMismatchException
import com.qleex.auth.oauth.OAuthProviderDisabledException
import com.qleex.auth.sender.SenderException
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.validation.FieldError
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestControllerAdvice
class GlobalExceptionHandler {

    private val log = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)

    @ExceptionHandler(AccessDeniedException::class)
    fun handleAccessDenied(ex: AccessDeniedException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.FORBIDDEN)
            .body(ApiResponse.error(ex.message ?: "Access denied", ErrorCode.FORBIDDEN))

    @ExceptionHandler(BadCredentialsException::class)
    fun handleBadCredentials(ex: BadCredentialsException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse.error(ex.message ?: "Authentication failed", ErrorCode.UNAUTHORIZED))

    /**
     * Step-up auth failures from `ReAuthService` — STALE_AUTH (token too old or
     * malformed) or MISSING_OTP_MARKER (user did not re-OTP before the high-risk
     * action). Always 401 so the frontend renders a uniform "please re-authenticate"
     * prompt; the `reason` field is logged but NOT sent to the user (the message
     * already describes the action they need to take).
     */
    @ExceptionHandler(ReAuthFailure::class)
    fun handleReAuth(ex: ReAuthFailure): ResponseEntity<ApiResponse<Nothing>> {
        log.info("Re-auth required: reason={}, message={}", ex.reason, ex.message)
        return ResponseEntity
            .status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse.error(ex.message ?: "Re-authentication required", ErrorCode.UNAUTHORIZED))
    }

    /**
     * Refresh-token reuse-leeway grace hit (benign same-device rotation race) —
     * see [RefreshGraceConflictException]. Mapped to 409 (NOT the 401 of terminal
     * auth failures) with a stable [ErrorCode.REFRESH_GRACE_RETRY] so the Next.js
     * BFF can tell this transient race apart from a dead session: on this signal
     * it keeps the already-rotated `qleex_rt` cookie and lets the client retry,
     * instead of deleting the cookie and forcing a logout. Logged at info — it's
     * an expected, self-healing race, not an error.
     */
    @ExceptionHandler(RefreshGraceConflictException::class)
    fun handleRefreshGraceConflict(ex: RefreshGraceConflictException): ResponseEntity<ApiResponse<Nothing>> {
        log.info("Refresh grace-race (benign same-device replay in window): {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(ApiResponse.error(ex.message ?: "Refresh retry", ErrorCode.REFRESH_GRACE_RETRY))
    }

    /**
     * Refresh presented on the wrong surface — see [RefreshSurfaceMismatchException].
     * Mapped to 409 (NOT 401) because the refresh token is still VALID on the surface
     * it was minted for; only this request is out of scope. The BFF keys on the 409 +
     * [ErrorCode.REFRESH_SURFACE_MISMATCH] to KEEP the `qleex_rt` cookie, which may be
     * shared with the legitimate surface. Logged at info — it is an expected outcome
     * of cross-surface navigation, not an error.
     */
    @ExceptionHandler(RefreshSurfaceMismatchException::class)
    fun handleRefreshSurfaceMismatch(
        ex: RefreshSurfaceMismatchException,
    ): ResponseEntity<ApiResponse<Nothing>> {
        log.info("Refresh surface mismatch (RT kept, request out of scope): {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(ApiResponse.error(ex.message ?: "Surface mismatch", ErrorCode.REFRESH_SURFACE_MISMATCH))
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidationErrors(ex: MethodArgumentNotValidException): ResponseEntity<ApiResponse<Nothing>> {
        val errors = ex.bindingResult.allErrors.joinToString("; ") { error ->
            if (error is FieldError) "${error.field}: ${error.defaultMessage}"
            else error.defaultMessage ?: "Validation error"
        }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse.error(errors, ErrorCode.VALIDATION_ERROR))
    }

    /**
     * An unparseable request BODY — malformed JSON, a string where a UUID/enum
     * was declared, an explicit `null` for a non-nullable Kotlin field.
     *
     * Same reasoning as [handleMissingParam] above: without this it falls
     * through to `handleGeneral` and a client's typo is logged and alerted as a
     * server fault. The client sent garbage; that is a 400. The exception
     * message is NOT echoed — it embeds the offending payload fragment and the
     * target class name.
     */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadableBody(
        @Suppress("UNUSED_PARAMETER") ex: HttpMessageNotReadableException,
    ): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse.error("Malformed request body", ErrorCode.VALIDATION_ERROR))

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(ex: MethodArgumentTypeMismatchException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse.error("Invalid value '${ex.value}' for parameter '${ex.name}'", ErrorCode.VALIDATION_ERROR))

    // PR-25 review-fix HIGH-1: a missing required @RequestParam was previously
    // falling through to handleGeneral and surfacing as an opaque 500. Spring
    // throws MissingServletRequestParameterException distinct from the
    // type-mismatch case (which fires only when the value is present but
    // unparseable). Surface as 400 so operator tooling that omits a query
    // param gets a useful message instead of "Internal server error".
    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun handleMissingParam(ex: MissingServletRequestParameterException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse.error("Required parameter '${ex.parameterName}' is missing", ErrorCode.VALIDATION_ERROR))

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ResponseEntity<ApiResponse<Nothing>> {
        // Do NOT echo ex.message to the client — IllegalArgumentException is thrown by
        // require(...) guards across the codebase (JWT/config parsing, service-layer
        // assertions) and its message can carry internal state (user IDs, config). Log
        // it server-side, return a static message.
        log.warn("IllegalArgumentException → 400: {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(ApiResponse.error("Bad request", ErrorCode.VALIDATION_ERROR))
    }

    @ExceptionHandler(NotFoundException::class)
    fun handleNotFound(ex: NotFoundException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .body(ApiResponse.error(ex.message ?: "Not found", ex.errorCode))

    @ExceptionHandler(BusinessRuleException::class)
    fun handleBusinessRule(ex: BusinessRuleException): ResponseEntity<ApiResponse<Nothing>> {
        // Rate-limit-shaped errors must return 429 so client retry policies
        // and Cloudflare rule-sets back off correctly — 409 reads as "data
        // conflict, retry immediately" which is the opposite of what a
        // throttle signal means.
        val status = when (ex.errorCode) {
            ErrorCode.EMAIL_DOMAIN_THROTTLED,
            ErrorCode.EMAIL_IP_BLOCK_THROTTLED,
            ErrorCode.EMAIL_ABUSE_FROZEN -> HttpStatus.TOO_MANY_REQUESTS
            // 400 (not 429) — "this kind of email isn't accepted"
            // is a validation-shaped error, not a rate-limit signal.
            // PR-35 §9.3 row 5.
            ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED -> HttpStatus.BAD_REQUEST
            else -> HttpStatus.CONFLICT
        }
        return ResponseEntity
            .status(status)
            .body(ApiResponse.error(ex.message ?: "Business rule violation", ex.errorCode, ex.details))
    }

    // Two writers raced on the same entity (typically two admin tabs editing the
    // same master). Surface as 409 so the client can refetch + retry on top of
    // the latest server state instead of silently overwriting the other admin's
    // change.
    @ExceptionHandler(OptimisticLockingFailureException::class)
    fun handleOptimisticLock(ex: OptimisticLockingFailureException): ResponseEntity<ApiResponse<Nothing>> {
        log.info("Optimistic lock conflict: {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(
                ApiResponse.error(
                    "Запись была изменена другим администратором — обновите страницу и повторите",
                    ErrorCode.CONCURRENT_MODIFICATION,
                ),
            )
    }

    /**
     * SERIALIZABLE-isolation transaction race (Postgres SQLState 40001). Surfaces
     * as 409 so the client can refetch + retry instead of getting an opaque 500.
     * We do NOT auto-retry server-side because the operations are user-intent
     * (a click) — silent retry could double-apply if the original commit landed.
     *
     * **Error code: `CONCURRENT_MODIFICATION`** (Stage 4 reconciliation). Used to
     * be `EMAIL_CHANGE_CONFLICT` which made sense when email-management was the
     * only consumer; now phone-management + identity-management surfaces all
     * funnel through this handler, and a "Google disconnect conflict" surfacing
     * as `EMAIL_CHANGE_CONFLICT` is confusing for API consumers.
     *
     * **FE backwards compatibility**: existing FE handlers keyed on
     * `EMAIL_CHANGE_CONFLICT` will see `CONCURRENT_MODIFICATION` instead. The
     * user-visible message is identical ("параллельный запрос — повторите
     * попытку"), and the only programmatic effect was "retry" — which works
     * just as well off the new code. FE should add `CONCURRENT_MODIFICATION` to
     * the retry-friendly error set; old `EMAIL_CHANGE_CONFLICT` handlers
     * become dead code over time.
     */
    @ExceptionHandler(org.springframework.dao.CannotSerializeTransactionException::class)
    fun handleSerializationConflict(
        ex: org.springframework.dao.CannotSerializeTransactionException,
    ): ResponseEntity<ApiResponse<Nothing>> {
        log.warn("Transaction serialization conflict: {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .body(
                ApiResponse.error(
                    "Параллельный запрос — повторите попытку",
                    ErrorCode.CONCURRENT_MODIFICATION,
                ),
            )
    }

    @ExceptionHandler(OAuthProviderDisabledException::class)
    fun handleOAuthDisabled(ex: OAuthProviderDisabledException): ResponseEntity<ApiResponse<Nothing>> =
        ResponseEntity
            .status(HttpStatus.FORBIDDEN)
            .body(ApiResponse.error(ex.message ?: "OAuth provider disabled", ex.errorCode))

    @ExceptionHandler(io.github.resilience4j.circuitbreaker.CallNotPermittedException::class)
    fun handleCircuitBreakerOpen(
        ex: io.github.resilience4j.circuitbreaker.CallNotPermittedException,
    ): ResponseEntity<ApiResponse<Nothing>> {
        log.warn("Circuit breaker open: {}", ex.message)
        return ResponseEntity
            .status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(ApiResponse.error("Payment service temporarily unavailable", ErrorCode.PROVIDER_UNAVAILABLE))
    }

    /**
     * Provider-side failure while sending an OTP (SMS via smsc.ru, or the
     * Telegram Gateway) — e.g. smsc.ru auth/throttle/`error_code`, gateway
     * `BALANCE_NOT_ENOUGH`, or a transport timeout. This is an upstream outage,
     * NOT an application bug, so it must NOT surface as the opaque 500
     * "Internal server error" that [handleGeneral] returns (which reads to the
     * user as "the app is broken" and to uptime probes as an app fault).
     *
     * Mapped to 503 + [ErrorCode.PROVIDER_UNAVAILABLE] so the client renders a
     * transient "try again later" and alerting classifies it as a dependency
     * outage. The provider's raw error text (`ex.message`, `ex.errorCode`) is
     * logged server-side only — it can carry provider internals we don't leak
     * to the caller.
     */
    @ExceptionHandler(SenderException::class)
    fun handleSenderException(ex: SenderException): ResponseEntity<ApiResponse<Nothing>> {
        log.error("OTP delivery failed (provider={}, code={}): {}", ex.provider, ex.errorCode, ex.message)
        return ResponseEntity
            .status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(
                ApiResponse.error(
                    "Не удалось отправить код — сервис отправки временно недоступен, попробуйте позже",
                    ErrorCode.PROVIDER_UNAVAILABLE,
                ),
            )
    }

    @ExceptionHandler(Exception::class)
    fun handleGeneral(ex: Exception): ResponseEntity<ApiResponse<Nothing>> {
        log.error("Unhandled exception", ex)
        return ResponseEntity
            .status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ApiResponse.error("Internal server error", ErrorCode.INTERNAL_ERROR))
    }
}
