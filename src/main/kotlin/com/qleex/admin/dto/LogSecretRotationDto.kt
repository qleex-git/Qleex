package com.qleex.admin.dto

import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * Request body for `POST /api/v1/admin/audit/secret-rotated`.
 *
 * Drives the canonical `SECRET_ROTATED` audit event referenced by
 * `docs/secrets-rotation.md` § Принципы. Operators call this immediately
 * after the actual rotation (typically `yc lockbox version add`) so the
 * rotation lands on the immutable audit hash chain.
 *
 * @property kind Uppercase env-var-style identifier of what was rotated
 *   (e.g. `JWT_SECRET`, `OTP_PEPPER`, `TBANK_PASSWORD`). Validated against
 *   `^[A-Z][A-Z0-9_]{1,63}$` — matches our env-var convention without
 *   restricting to a hardcoded enum (which would force a code change for
 *   each new third-party secret).
 * @property reason Free-text rationale (≤500 chars) — typically the rotation
 *   trigger ("monthly cadence", "post-launch", "compromise — see
 *   incident-2026-…"). Required for DANGEROUS_PERMISSIONS write endpoints
 *   (StaffEndpointSecurityTest enforces this convention across the admin
 *   surface).
 */
data class LogSecretRotationDto(
    @field:Pattern(
        regexp = "^[A-Z][A-Z0-9_]{1,63}$",
        message = "kind must be UPPER_SNAKE_CASE, 2..64 chars (e.g. JWT_SECRET)",
    )
    val kind: String,

    @field:Size(max = 500, message = "reason must be 500 chars or fewer")
    val reason: String? = null,
)
