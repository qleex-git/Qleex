package com.qleex.auth.oauth

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.qleex.audit.AuditService
import com.qleex.auth.AuthService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.springframework.security.authentication.BadCredentialsException
import java.util.Date

/**
 * JWKS RS256 verification-boundary tests for [GoogleOAuthService.verifyIdToken]
 * and [AppleOAuthService.verifyIdToken] (the nonce-aware internal overload).
 *
 * Strategy: a real RSA keypair is minted with Nimbus [RSAKeyGenerator]; the
 * matching PUBLIC JWK set is served from a WireMock endpoint that the service's
 * `jwkSource by lazy {}` fetches over HTTP. Tokens are signed with the private
 * key so the full Nimbus `DefaultJWTProcessor` pipeline (signature + claim
 * verification) runs exactly as in production — only the network hop to
 * Google/Apple is swapped for the local stub.
 *
 * Each test constructs a FRESH service so the lazy JWKS fetch binds to that
 * test's WireMock base URL (a single keypair is shared across tests for speed;
 * the "bad signature" case mints a second, unrelated keypair).
 */
class OAuthVerifyIdTokenTest {

    private val authService: AuthService = mock()
    private val auditService: AuditService = mock()

    private lateinit var wireMock: WireMockServer

    // One signing key for the whole suite (cheap to reuse — only the bad-sig
    // case needs a second key).
    private val signingKey: RSAKey = RSAKeyGenerator(2048)
        .keyID("test-key-1")
        .keyUse(KeyUse.SIGNATURE)
        .algorithm(JWSAlgorithm.RS256)
        .generate()

    private val issuer = "https://accounts.google.test"
    private val clientId = "qleex-oauth-client-id"
    private val jwksPath = "/oauth/jwks"

    @BeforeEach
    fun setUp() {
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()
        // Serve the PUBLIC half of our keypair as a standard JWKS document.
        wireMock.stubFor(
            get(urlPathEqualTo(jwksPath)).willReturn(
                aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(com.nimbusds.jose.jwk.JWKSet(signingKey).toPublicJWKSet().toString()),
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        wireMock.stop()
    }

    private fun googleProps(
        clientId: String = this.clientId,
        issuer: String = this.issuer,
    ) = OAuthProperties.ProviderProperties(
        enabled = true,
        clientId = clientId,
        jwksUri = "${wireMock.baseUrl()}$jwksPath",
        issuer = issuer,
    )

    private fun googleService(props: OAuthProperties.ProviderProperties = googleProps()): GoogleOAuthService =
        GoogleOAuthService(OAuthProperties(google = props), authService, auditService)

    private fun appleService(props: OAuthProperties.ProviderProperties = googleProps()): AppleOAuthService =
        AppleOAuthService(OAuthProperties(apple = props), authService, auditService)

    /**
     * Mint a signed JWT. Defaults produce a token that the service must ACCEPT
     * (valid iss/aud/sub/iat/exp, RS256, kid matches the served JWKS). Each
     * argument overrides one dimension so a single helper drives every reject
     * case.
     */
    private fun signedToken(
        issuer: String = this.issuer,
        audience: String = this.clientId,
        subject: String = "user-sub-12345",
        expiresInSeconds: Long = 600,
        azp: String? = null,
        nonce: String? = null,
        keyId: String = signingKey.keyID,
        signer: RSAKey = signingKey,
    ): String {
        val now = System.currentTimeMillis()
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(audience)
            .subject(subject)
            .issueTime(Date(now))
            .expirationTime(Date(now + expiresInSeconds * 1000))
            .apply {
                if (azp != null) claim("azp", azp)
                if (nonce != null) claim("nonce", nonce)
            }
            .build()
        val header = JWSHeader.Builder(JWSAlgorithm.RS256)
            .keyID(keyId)
            .type(JOSEObjectType.JWT)
            .build()
        return SignedJWT(header, claims).apply { sign(RSASSASigner(signer.toRSAPrivateKey())) }.serialize()
    }

    // ── Google: happy path ───────────────────────────────────────────────────────

    @Test
    fun `google accepts a valid signed token and returns claims`() {
        val claims = googleService().verifyIdToken(signedToken(), expectedNonce = null)
        assertEquals("user-sub-12345", claims.subject)
    }

    @Test
    fun `google accepts when azp equals clientId`() {
        val claims = googleService().verifyIdToken(signedToken(azp = clientId), expectedNonce = null)
        assertEquals("user-sub-12345", claims.subject)
    }

    // ── Google: reject paths ─────────────────────────────────────────────────────

    @Test
    fun `google rejects wrong audience`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(audience = "some-other-client"), expectedNonce = null)
        }
    }

    @Test
    fun `google rejects wrong issuer`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(issuer = "https://evil.test"), expectedNonce = null)
        }
    }

    @Test
    fun `google rejects a token signed by a different key (bad signature)`() {
        // A second, unrelated keypair whose public half is NOT in the served
        // JWKS → key selector finds no match → verification fails.
        val attackerKey = RSAKeyGenerator(2048)
            .keyID(signingKey.keyID) // same kid, different key material → signature still fails
            .keyUse(KeyUse.SIGNATURE)
            .algorithm(JWSAlgorithm.RS256)
            .generate()
        val forged = signedToken(signer = attackerKey)

        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(forged, expectedNonce = null)
        }
    }

    @Test
    fun `google rejects an expired token`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(expiresInSeconds = -120), expectedNonce = null)
        }
    }

    @Test
    fun `google rejects when azp present but mismatched`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(azp = "not-our-client"), expectedNonce = null)
        }
    }

    @Test
    fun `google rejects garbage that is not a JWT`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken("not-a-jwt", expectedNonce = null)
        }
    }

    // ── Google: nonce (connect flow) ─────────────────────────────────────────────

    @Test
    fun `google accepts matching nonce on the connect path`() {
        val claims = googleService().verifyIdToken(signedToken(nonce = "nonce-abc"), expectedNonce = "nonce-abc")
        assertEquals("user-sub-12345", claims.subject)
    }

    @Test
    fun `google rejects mismatched nonce on the connect path`() {
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(nonce = "nonce-abc"), expectedNonce = "nonce-DIFFERENT")
        }
    }

    @Test
    fun `google rejects missing nonce when one is expected`() {
        // Token carries no nonce claim but the connect path demands one.
        assertThrows(BadCredentialsException::class.java) {
            googleService().verifyIdToken(signedToken(nonce = null), expectedNonce = "nonce-required")
        }
    }

    // ── Apple: symmetric coverage ────────────────────────────────────────────────

    @Test
    fun `apple accepts a valid signed token`() {
        val claims = appleService().verifyIdToken(signedToken(), expectedNonce = null)
        assertEquals("user-sub-12345", claims.subject)
    }

    @Test
    fun `apple rejects wrong audience`() {
        assertThrows(BadCredentialsException::class.java) {
            appleService().verifyIdToken(signedToken(audience = "other"), expectedNonce = null)
        }
    }

    @Test
    fun `apple rejects wrong issuer`() {
        assertThrows(BadCredentialsException::class.java) {
            appleService().verifyIdToken(signedToken(issuer = "https://evil.test"), expectedNonce = null)
        }
    }

    @Test
    fun `apple rejects an expired token`() {
        assertThrows(BadCredentialsException::class.java) {
            appleService().verifyIdToken(signedToken(expiresInSeconds = -300), expectedNonce = null)
        }
    }

    @Test
    fun `apple rejects mismatched nonce on the connect path`() {
        assertThrows(BadCredentialsException::class.java) {
            appleService().verifyIdToken(signedToken(nonce = "n1"), expectedNonce = "n2")
        }
    }
}
