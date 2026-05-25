package com.qleex.auth.identity

import com.qleex.users.enums.AuthProvider
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant

/**
 * Wire DTOs for the Stage-4 identity-management surface. Kept in one file
 * because each is small and they're all used by the same controller.
 */

/** Request body for `POST /me/identities/connect/google` and `/apple`. */
data class OAuthConnectDto(
    /**
     * The id_token from Google Identity Services / AppleID JS SDK.
     * Verified server-side via JWKS + nonce check + aud/azp/iss/exp/sub.
     */
    @field:NotBlank
    @field:Size(max = 8192, message = "id_token too long")
    val idToken: String,

    /**
     * The nonce returned by `POST /me/identities/connect-nonce`. Echoed
     * back by Google/Apple into the id_token's `nonce` claim — server
     * verifies + consumes (single-use). Prevents replay of an id_token
     * captured from the login flow (which doesn't carry a server-issued
     * nonce).
     */
    @field:NotBlank
    @field:Size(max = 64)
    val nonce: String,
)

/** Response for `POST /me/identities/connect-nonce`. */
data class ConnectNonceDto(
    val nonce: String,
    val expiresInSeconds: Long,
)

/** Response for `POST /me/identities/connect/telegram`. */
data class TelegramConnectIntentDto(
    /**
     * The opaque link token to embed in the bot deeplink. NOT shown to the
     * user directly — the FE composes the deeplink URL.
     */
    val linkToken: String,
    /**
     * Full deeplink the FE opens in a new tab. Bot's `/start link_<token>`
     * handler consumes it and creates the verified TELEGRAM identity.
     */
    val deepLink: String,
    val expiresInSeconds: Long,
)

/** One row in the connected-accounts list. */
data class IdentitySummaryDto(
    val provider: AuthProvider,
    val maskedSubject: String,
    /**
     * Alias for `UserAuthIdentity.createdAt`. No separate `verified_at`
     * column today — for OAuth/TG providers the creation IS the
     * verification (synchronous), so createdAt is accurate. For EMAIL the
     * row may exist with verified=false during pending windows; this list
     * filters to verified=true.
     */
    val verifiedAt: Instant,
    /**
     * Whether the user can disconnect this identity via the identity
     * surface. False for EMAIL/PHONE (use the dedicated change-flow) AND
     * for the last-remaining verified identity (else the user locks
     * themselves out). FE disables/hides the disconnect button per this
     * flag.
     */
    val canDisconnect: Boolean,
    /**
     * Human-readable reason WHEN canDisconnect is false. One of:
     * `"USE_DEDICATED_SURFACE"`, `"LAST_REMAINING"`, `null` (when
     * canDisconnect=true).
     */
    val cannotDisconnectReason: String? = null,
)

/** Response for `GET /me/identities`. */
data class IdentityListResponseDto(
    val identities: List<IdentitySummaryDto>,
)
