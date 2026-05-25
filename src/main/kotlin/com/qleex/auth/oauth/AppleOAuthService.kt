package com.qleex.auth.oauth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.OAuthLoginDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.users.enums.AuthProvider
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.util.HashSet

@Service
class AppleOAuthService(
    private val oAuthProperties: OAuthProperties,
    private val authService: AuthService,
    private val auditService: AuditService,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(AppleOAuthService::class.java)

    private val jwkSource by lazy {
        JWKSourceBuilder.create<SecurityContext>(URI(oAuthProperties.apple.jwksUri).toURL()).build()
    }

    @Transactional
    fun authenticate(
        dto: OAuthLoginDto,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: com.qleex.legal.LegalRegistrationContext? = null,
    ): com.qleex.auth.dto.AuthVerifyResponseDto {
        if (!oAuthProperties.apple.enabled) {
            auditService.log(action = "OAUTH_PROVIDER_DISABLED", entityType = "AUTH", metadata = """{"provider":"apple"}""")
            throw OAuthProviderDisabledException("apple")
        }

        val claims = verifyIdToken(dto.idToken)
        val sub = claims.subject ?: throw BadCredentialsException("Authentication failed")

        return when (val outcome = authService.findOrCreateUserOrPending(
            AuthProvider.APPLE, sub, context, legalContext,
        )) {
            is com.qleex.auth.registration.RegistrationOutcome.Existing -> {
                if (outcome.user.status in AuthService.BLOCKED_STATUSES) {
                    throw BadCredentialsException("Authentication failed")
                }
                auditService.log(action = "OAUTH_LOGIN", actorId = outcome.user.id, entityType = "AUTH", metadata = """{"provider":"apple"}""")
                val tokens = authService.generateTokens(outcome.user, dto.deviceId, AuthProvider.APPLE, isNewUser = false)
                com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, com.qleex.auth.dto.AuthVerifyResponseDto.NEXT_HOME)
            }
            is com.qleex.auth.registration.RegistrationOutcome.NewCreated -> {
                if (outcome.user.status in AuthService.BLOCKED_STATUSES) {
                    throw BadCredentialsException("Authentication failed")
                }
                auditService.log(action = "OAUTH_LOGIN", actorId = outcome.user.id, entityType = "AUTH", metadata = """{"provider":"apple"}""")
                val tokens = authService.generateTokens(outcome.user, dto.deviceId, AuthProvider.APPLE, isNewUser = true)
                com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, com.qleex.auth.dto.AuthVerifyResponseDto.NEXT_NAME)
            }
            is com.qleex.auth.registration.RegistrationOutcome.NewPending -> {
                auditService.log(
                    action = "OAUTH_LOGIN_PENDING_REGISTRATION",
                    entityType = "AUTH",
                    metadata = """{"provider":"apple"}""",
                )
                com.qleex.auth.dto.AuthVerifyResponseDto.pending(outcome.rawToken, outcome.expiresInSeconds)
            }
        }
    }

    private fun verifyIdToken(idToken: String): JWTClaimsSet =
        verifyIdToken(idToken, expectedNonce = null)

    /**
     * Stage 4 — nonce-aware verification for the identity-management
     * connect flow. See GoogleOAuthService.verifyIdToken(String,String?)
     * for the rationale.
     */
    internal fun verifyIdToken(idToken: String, expectedNonce: String?): JWTClaimsSet {
        try {
            val props = oAuthProperties.apple
            val processor = DefaultJWTProcessor<SecurityContext>()
            processor.jwsTypeVerifier = DefaultJOSEObjectTypeVerifier.JWT
            processor.jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.RS256, jwkSource)
            processor.jwtClaimsSetVerifier = DefaultJWTClaimsVerifier(
                JWTClaimsSet.Builder().issuer(props.issuer).build(),
                HashSet(listOf("sub", "iat", "exp")),
            )
            val claims = processor.process(idToken, null)

            val audiences = claims.audience
            if (props.clientId !in audiences) {
                throw BadCredentialsException("Authentication failed")
            }

            // M8 — see GoogleOAuthService.verifyIdToken for rationale.
            val azp = claims.getStringClaim("azp")
            if (azp != null && azp != props.clientId) {
                throw BadCredentialsException("Authentication failed")
            }

            // Stage 4 nonce check — only fires on the connect path.
            if (expectedNonce != null) {
                val tokenNonce = claims.getStringClaim("nonce")
                if (tokenNonce == null || tokenNonce != expectedNonce) {
                    throw BadCredentialsException("Authentication failed")
                }
            }

            return claims
        } catch (ex: BadCredentialsException) {
            throw ex
        } catch (ex: Exception) {
            log.debug("Apple ID token verification failed: {}", ex.message)
            throw BadCredentialsException("Authentication failed")
        }
    }
}
