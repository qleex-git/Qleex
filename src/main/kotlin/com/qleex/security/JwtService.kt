package com.qleex.security

import com.qleex.auth.AccountContext
import com.qleex.auth.AuthSurface
import com.qleex.users.entity.User
import io.jsonwebtoken.Claims
import io.jsonwebtoken.JwtException
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.io.Decoders
import io.jsonwebtoken.security.Keys
import io.jsonwebtoken.security.SignatureException
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.stereotype.Service
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey

// W3 audit-fix: MeterRegistry inject через field (optional) — not constructor — чтобы
// не ломать ~18 существующих JwtService(...) конструкций в тестах. Counter
// `jwt.secondary_verifications_total` нужен для observability rotation
// (см. docs/secrets-rotation.md Phase 2 — operator должен видеть когда=0).

/**
 * JWT issuance + verification with **dual-key rotation** support.
 *
 * **Issuance**: всегда primary `app.jwt.secret`.
 *
 * **Verification**: пробует primary, при SignatureException проверяет secondary
 * (`app.jwt.secondary-secret`, опциональный). Это позволяет ротировать JWT-секрет без
 * invalidation активных сессий:
 *  1. Deploy: secondary = old_secret, primary = new_secret. Все новые токены подписываются new_secret.
 *  2. Wait 30 дней (RT lifetime) → все старые AT/RT истекают / ротируются на new_secret.
 *  3. Deploy: secondary unset.
 *
 * Подробнее: docs/secrets-rotation.md.
 *
 * **Безопасность**: secondary не используется для issue, только для verify. Если secondary
 * скомпрометирован — атакующий может проверять подписи (бесполезно), но не подписывать новые.
 */
@Service
class JwtService(
    @Value("\${app.jwt.secret}") private val secret: String,
    @Value("\${app.jwt.secondary-secret:}") private val secondarySecret: String,
    @Value("\${app.jwt.access-token-expiration}") private val accessTokenExpiration: Long,
    @Value("\${app.jwt.staff-access-token-expiration:300000}") private val staffAccessTokenExpiration: Long,
    private val environment: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Optional — null in unit tests, injected from Spring context in prod. */
    @Autowired(required = false)
    private var meterRegistry: MeterRegistry? = null

    companion object {
        /** HMAC-SHA256 requires 32 bytes → 43 Base64 characters minimum. */
        const val MIN_SECRET_LENGTH = 43
        private val INSECURE_PROFILES = setOf("local", "test", "e2e")
    }

    private val signingKey: SecretKey by lazy {
        Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret))
    }

    /** Optional fallback key for verification only (never for issuance). null если secondary не задан. */
    private val secondaryVerifyKey: SecretKey? by lazy {
        if (secondarySecret.isBlank()) null
        else Keys.hmacShaKeyFor(Decoders.BASE64.decode(secondarySecret))
    }

    @PostConstruct
    fun validateSecret() {
        val isInsecureProfile = environment.activeProfiles.any { it in INSECURE_PROFILES }

        // Validate Base64 is decodable and non-empty (all profiles)
        val decoded = try {
            Decoders.BASE64.decode(secret)
        } catch (e: Exception) {
            throw IllegalStateException("JWT_SECRET is not valid Base64: ${e.message}", e)
        }
        require(decoded.isNotEmpty()) {
            "JWT_SECRET must not be empty — set a random 32+ byte Base64 key"
        }

        if (!isInsecureProfile) {
            // Prod/staging: enforce length + eagerly init to catch WeakKeyException
            require(secret.length >= MIN_SECRET_LENGTH) {
                "JWT_SECRET must be at least $MIN_SECRET_LENGTH characters for HMAC-SHA256 (current: ${secret.length})"
            }
            signingKey // Eager init — triggers WeakKeyException if key too short
        }

        // Validate secondary if set (any profile, only when non-empty).
        if (secondarySecret.isNotBlank()) {
            val decodedSecondary = try {
                Decoders.BASE64.decode(secondarySecret)
            } catch (e: Exception) {
                throw IllegalStateException("JWT_SECONDARY_SECRET is set but not valid Base64: ${e.message}", e)
            }
            require(decodedSecondary.isNotEmpty()) {
                "JWT_SECONDARY_SECRET, if set, must not be empty"
            }
            // Identical-keys check — UNCONDITIONAL (any profile). Setting secondary == primary
            // защищает rotation от accidental misconfiguration во ВСЕХ env'ах, включая dev.
            require(secret != secondarySecret) {
                "JWT_SECONDARY_SECRET must differ from JWT_SECRET (rotation requires distinct keys)"
            }
            if (!isInsecureProfile) {
                require(secondarySecret.length >= MIN_SECRET_LENGTH) {
                    "JWT_SECONDARY_SECRET must be at least $MIN_SECRET_LENGTH chars (current: ${secondarySecret.length})"
                }
                secondaryVerifyKey // Eager init
            }
            log.info("JWT dual-key rotation enabled (verify falls back to secondary key)")
        }
    }

    /**
     * Issue a new access-token for [user].
     *
     * [sessionId] (optional) is encoded as the `sid` claim — it lets
     * `/me/sessions` match the current session to a `refresh_tokens` row for
     * the `isCurrent` flag and the «revoke-other-sessions» flow. Passing
     * `null` is allowed for paths that don't bind to a specific refresh
     * token (e.g. legacy test-data routes); the resulting AT works for
     * normal API calls but cannot be matched against the sessions list.
     */
    fun generateAccessToken(user: User, sessionId: UUID? = null, surface: AuthSurface? = null): String {
        val now = System.currentTimeMillis()
        val ttl = if (user.role.isStaff) staffAccessTokenExpiration else accessTokenExpiration
        val builder = Jwts.builder()
            .subject(user.id!!.toString())
            .claim("role", user.role.name)
            .claim("ctx", user.accountContext.name)
            .issuedAt(Date(now))
            .expiration(Date(now + ttl))
        if (sessionId != null) {
            builder.claim("sid", sessionId.toString())
        }
        // `srf` binds the token to the surface it was minted for (cross-surface
        // isolation). Omitted when unknown → legacy / non-browser tokens stay
        // enforcement-exempt (see JwtAuthFilter). See AuthSurface.
        if (surface != null) {
            builder.claim("srf", surface.name)
        }
        return builder
            .signWith(signingKey) // ВСЕГДА primary
            .compact()
    }

    /**
     * Extract the `sid` claim if present. Pre-V68 tokens (and test-route
     * tokens) don't carry it — returns null in that case.
     */
    fun extractSessionId(token: String): UUID? =
        extractClaims(token).get("sid", String::class.java)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    fun extractUserId(token: String): UUID =
        UUID.fromString(extractClaims(token).subject)

    /** Returns `iat` claim as epoch millis. Used by the access-token revocation blocklist. */
    fun extractIssuedAtMs(token: String): Long =
        extractClaims(token).issuedAt.time

    fun extractRole(token: String): String =
        extractClaims(token).get("role", String::class.java)

    // Backwards compatibility: tokens issued before I25 (parallel accounts) don't have
    // "ctx" claim — default to CLIENT, the original single-account context.
    // All newly issued tokens MUST contain "ctx"; this fallback is for pre-existing tokens only.
    fun extractContext(token: String): AccountContext {
        val raw = extractClaims(token).get("ctx", String::class.java)
            ?: return AccountContext.CLIENT  // legacy token without ctx claim
        return AccountContext.fromHeader(raw)
            ?: throw JwtException("Unrecognized account context: $raw")
    }

    /**
     * Extract the `srf` (surface) claim — the surface the token was bound to at
     * issue time. Returns null for legacy tokens minted before surface-binding;
     * the filter treats null as "unbound → don't enforce". See [AuthSurface].
     */
    fun extractSurface(token: String): AuthSurface? =
        AuthSurface.fromName(extractClaims(token).get("srf", String::class.java))

    fun isTokenValid(token: String): Boolean =
        runCatching { extractClaims(token).expiration.after(Date()) }.getOrElse { false }

    /**
     * Парсит токен. Сначала пробует primary key; при SignatureException И наличии secondary
     * пробует secondary. Все остальные ошибки (expired, malformed, unsupported) пробрасываются
     * без fallback — secondary не должен расширять класс «валидных» токенов, только подписи.
     */
    private fun extractClaims(token: String): Claims =
        try {
            Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .payload
        } catch (e: SignatureException) {
            val secondary = secondaryVerifyKey ?: throw e
            // Secondary verify попытка. Любые exceptions (Expired/Malformed) пробрасываются
            // без дополнительного fallback — secondary расширяет signing key set, не TTL.
            val claims = Jwts.parser()
                .verifyWith(secondary)
                .build()
                .parseSignedClaims(token)
                .payload
            // Counter для observability rotation: operator должен видеть тренд → 0 после Phase 2.
            meterRegistry?.counter("jwt.secondary_verifications_total")?.increment()
            log.debug("JWT verified via secondary key (rotation in progress) for sub={}", claims.subject)
            claims
        }
}
