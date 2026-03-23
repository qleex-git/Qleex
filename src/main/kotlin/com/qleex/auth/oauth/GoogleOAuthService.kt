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
class GoogleOAuthService(
    private val oAuthProperties: OAuthProperties,
    private val authService: AuthService,
    private val auditService: AuditService,
) {
    @Transactional
    fun authenticate(dto: OAuthLoginDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto {
        if (!oAuthProperties.google.enabled) {
            auditService.log(action = "OAUTH_PROVIDER_DISABLED", entityType = "AUTH", metadata = """{"provider":"google"}""")
            throw OAuthProviderDisabledException("google")
        }

        val claims = verifyIdToken(dto.idToken)
        val sub = claims.subject ?: throw BadCredentialsException("Missing sub in Google ID token")

        val (user, isNewUser) = authService.findOrCreateUser(AuthProvider.GOOGLE, sub, context)
        auditService.log(action = "OAUTH_LOGIN", actorId = user.id, entityType = "AUTH", metadata = """{"provider":"google"}""")
        return authService.generateTokens(user, dto.deviceId, isNewUser)
    }

    private fun verifyIdToken(idToken: String): JWTClaimsSet {
        try {
            val props = oAuthProperties.google
            val jwkSource = JWKSourceBuilder.create<SecurityContext>(URI(props.jwksUri).toURL()).build()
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
                throw BadCredentialsException("Invalid audience in Google ID token")
            }

            return claims
        } catch (ex: BadCredentialsException) {
            throw ex
        } catch (ex: Exception) {
            throw BadCredentialsException("Invalid Google ID token: ${ex.message}")
        }
    }
}
