package com.qleex.security

import com.qleex.auth.AccountContext
import com.qleex.users.entity.User
import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.io.Decoders
import io.jsonwebtoken.security.Keys
import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.stereotype.Service
import java.util.Date
import java.util.UUID
import javax.crypto.SecretKey

@Service
class JwtService(
    @Value("\${app.jwt.secret}") private val secret: String,
    @Value("\${app.jwt.access-token-expiration}") private val accessTokenExpiration: Long,
    @Value("\${app.jwt.staff-access-token-expiration:300000}") private val staffAccessTokenExpiration: Long,
    private val environment: Environment,
) {
    companion object {
        /** HMAC-SHA256 requires 32 bytes → 43 Base64 characters minimum. */
        const val MIN_SECRET_LENGTH = 43
        private val INSECURE_PROFILES = setOf("local", "test", "e2e")
    }

    private val signingKey: SecretKey by lazy {
        Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret))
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
    }

    fun generateAccessToken(user: User): String {
        val now = System.currentTimeMillis()
        val ttl = if (user.role.isStaff) staffAccessTokenExpiration else accessTokenExpiration
        return Jwts.builder()
            .subject(user.id!!.toString())
            .claim("role", user.role.name)
            .claim("ctx", user.accountContext.name)
            .issuedAt(Date(now))
            .expiration(Date(now + ttl))
            .signWith(signingKey)
            .compact()
    }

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
            ?: throw io.jsonwebtoken.JwtException("Unrecognized account context: $raw")
    }

    fun isTokenValid(token: String): Boolean =
        runCatching { extractClaims(token).expiration.after(Date()) }.getOrElse { false }

    private fun extractClaims(token: String): Claims =
        Jwts.parser()
            .verifyWith(signingKey)
            .build()
            .parseSignedClaims(token)
            .payload
}
