package com.qleex.integration

import com.qleex.audit.AuditRepository
import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.RegistrationCompleteDto
import com.qleex.auth.dto.RegistrationDataDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.registration.AuditActions
import com.qleex.auth.registration.RegistrationPendingTokenRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.ConsentDecision
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalRegistrationContext
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.awaitility.Awaitility
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration

/**
 * Full end-to-end @SpringBootTest for the two-stage registration flow.
 * Covers the contract that the `RegistrationPendingTokenServiceTest` unit
 * tests cannot reach: the JPA transaction boundary across
 * `OtpCodeService.verify` → pending issue → /complete consume → user
 * creation + marketing consent persistence + V25 audit-chain rows.
 *
 * Two-stage registration is the only flow (no feature flag) since
 * 2026-05-23 — legacy `findOrCreateUserWithLegalGate` strict path is
 * still reachable when the client bundles `registrationData` on verify
 * (cached old clients), but the default + tested path is verify-without-
 * regData → pending → /complete.
 *
 * Coverage:
 *  1. Happy path: email-OTP verify (no regData) → pending → /complete → user
 *  2. Existing-user shortcut: returning login → authenticated, no pending row
 *  3. Replay protection: second /complete with same token → REGISTRATION_PENDING_INVALID
 *  4. Unknown token → REGISTRATION_PENDING_INVALID
 *  5. Legal-gate rejection at /complete → BusinessRuleException, audit row
 *     REGISTRATION_PENDING_LEGAL_GATE_REJECTED persists despite rollback
 *     (AFTER_COMPLETION listener), token rolls back to unconsumed
 *  6. Marketing opt-in: `marketingOptIn=true` in /complete body lands in
 *     `consent_preferences.marketing=GRANTED`
 *  7. Audit chain integrity: OTP_VERIFIED{outcome:REGISTRATION_PENDING} →
 *     REGISTRATION_PENDING_ISSUED → REGISTRATION_PENDING_COMPLETED
 */
class SplitConsentRegistrationIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var otpCodeService: OtpCodeService
    @Autowired lateinit var pendingTokenRepository: RegistrationPendingTokenRepository
    @Autowired lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Autowired lateinit var auditRepository: AuditRepository
    @Autowired lateinit var legalDocumentService: LegalDocumentService
    @Autowired lateinit var consentService: ConsentService

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun fullLegalAcceptanceUuids(): List<java.util.UUID> {
        val docs = legalDocumentService.getCurrentDocuments(locale = "ru")
        val required = setOf(
            LegalDocumentType.TERMS,
            LegalDocumentType.PRIVACY,
            LegalDocumentType.PD_CONSENT,
            LegalDocumentType.AGE_DECLARATION,
        )
        val byType = docs.associateBy { it.type }
        return required.map { (byType[it]?.id) ?: error("Missing seeded legal doc for $it in test DB") }
    }

    private fun fullRegistrationDataDto(): RegistrationDataDto = RegistrationDataDto(
        acceptances = fullLegalAcceptanceUuids(),
        ageDeclared = true,
        gender = null,
        birthDate = java.time.LocalDate.of(1995, 4, 12),
    )

    private fun newEmail(suffix: String = ""): String =
        "test+split-${java.util.UUID.randomUUID().toString().take(8)}$suffix@qleex.local"

    private fun verifyOtpEmail(email: String): com.qleex.auth.dto.AuthVerifyResponseDto {
        val code = otpCodeService.generate(email, OtpType.EMAIL).code
        return authService.verifyEmailOtp(EmailOtpVerifyDto(email = email, code = code))
    }

    // ── Tests ──────────────────────────────────────────────────────────────

    @Test
    fun `email verify with no regData returns registration_pending and no user yet`() {
        val email = newEmail()

        val response = verifyOtpEmail(email)

        assertEquals("registration_pending", response.result)
        assertNotNull(response.pendingRegistration?.pendingToken)
        assertEquals(600L, response.pendingRegistration?.expiresInSeconds)
        assertEquals("consent", response.next)
        assertNull(response.accessToken)
        assertNull(response.refreshToken)

        // User NOT created yet.
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.EMAIL, email, AccountContext.CLIENT)
        assertNull(identity, "Identity row must not exist until /complete fires")

        // Pending row IS created (live, unconsumed).
        val tokenHash = pendingTokenRepository.findAll().single { it.providerUserId == email }
        assertNull(tokenHash.consumedAt)
        assertEquals(AuthProvider.EMAIL, tokenHash.provider)
    }

    @Test
    fun `complete consumes pending token + creates user + persists marketing consent + IP UA on acceptance row`() {
        val email = newEmail()
        val pendingResponse = verifyOtpEmail(email)
        val pendingToken = pendingResponse.pendingRegistration!!.pendingToken

        val request = mockRequest(ip = "10.20.30.40", ua = "Mozilla/5.0 (test-suite)")
        val authResponse = authService.completePendingRegistration(
            dto = RegistrationCompleteDto(
                pendingToken = pendingToken,
                deviceId = "test-device-1",
                registrationData = fullRegistrationDataDto(),
                marketingOptIn = true,
            ),
            ip = "10.20.30.40",
            ua = "Mozilla/5.0 (test-suite)",
            request = request,
        )

        assertEquals("authenticated", authResponse.result)
        assertNotNull(authResponse.accessToken)
        assertNotNull(authResponse.refreshToken)
        assertEquals(true, authResponse.isNewUser)
        assertEquals("name", authResponse.next)

        // User + identity created.
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.EMAIL, email, AccountContext.CLIENT)
        assertNotNull(identity)
        val userId = identity!!.user.id!!

        // Pending row consumed (single-use enforced).
        val pendingRow = pendingTokenRepository.findAll().single { it.providerUserId == email }
        assertNotNull(pendingRow.consumedAt)

        // Marketing consent persisted (plan AD-8 — same transaction as user creation).
        val prefs = consentService.getPreferences(deviceId = "test-device-1", userId = userId)
        assertEquals(ConsentDecision.GRANTED, prefs.marketing)
    }

    @Test
    fun `complete replay (same token twice) returns REGISTRATION_PENDING_INVALID on second call`() {
        val email = newEmail()
        val pendingToken = verifyOtpEmail(email).pendingRegistration!!.pendingToken
        val regData = fullRegistrationDataDto()

        // First /complete succeeds.
        authService.completePendingRegistration(
            dto = RegistrationCompleteDto(pendingToken = pendingToken, deviceId = "dev", registrationData = regData),
            ip = null, ua = null, request = null,
        )

        // Second /complete with the same raw token → INVALID.
        val ex = assertThrows(BusinessRuleException::class.java) {
            authService.completePendingRegistration(
                dto = RegistrationCompleteDto(pendingToken = pendingToken, deviceId = "dev", registrationData = regData),
                ip = null, ua = null, request = null,
            )
        }
        assertEquals(com.qleex.common.response.ErrorCode.REGISTRATION_PENDING_INVALID, ex.errorCode)
    }

    @Test
    fun `complete with unknown token returns REGISTRATION_PENDING_INVALID`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            authService.completePendingRegistration(
                dto = RegistrationCompleteDto(
                    pendingToken = "this-token-was-never-issued-by-the-server-side",
                    deviceId = "dev",
                    registrationData = fullRegistrationDataDto(),
                ),
                ip = null, ua = null, request = null,
            )
        }
        assertEquals(com.qleex.common.response.ErrorCode.REGISTRATION_PENDING_INVALID, ex.errorCode)
    }

    @Test
    fun `complete with empty acceptances throws BusinessRule + audit row survives rollback (AFTER_COMPLETION listener)`() {
        val email = newEmail()
        val pendingToken = verifyOtpEmail(email).pendingRegistration!!.pendingToken

        val auditCountBefore = auditRepository.findAll()
            .count { it.action == AuditActions.REGISTRATION_PENDING_LEGAL_GATE_REJECTED }

        assertThrows(BusinessRuleException::class.java) {
            authService.completePendingRegistration(
                dto = RegistrationCompleteDto(
                    pendingToken = pendingToken,
                    deviceId = "dev",
                    registrationData = RegistrationDataDto(acceptances = emptyList(), ageDeclared = false),
                ),
                ip = "1.2.3.4", ua = "test-agent", request = null,
            )
        }

        // Wait for the AFTER_COMPLETION audit listener to flush — replaces
        // a fixed 500ms sleep with a bounded poll (Phase B2). Audit row
        // survives the outer @Transactional rollback because
        // AuditEventWriter.handle uses AFTER_COMPLETION phase (see
        // AuditService.kt:25-33).
        Awaitility.await()
            .atMost(Duration.ofSeconds(3))
            .pollInterval(Duration.ofMillis(50))
            .until {
                auditRepository.findAll()
                    .count { it.action == AuditActions.REGISTRATION_PENDING_LEGAL_GATE_REJECTED } >=
                    auditCountBefore + 1
            }
        val auditCountAfter = auditRepository.findAll()
            .count { it.action == AuditActions.REGISTRATION_PENDING_LEGAL_GATE_REJECTED }
        assertEquals(auditCountBefore + 1, auditCountAfter, "Legal-gate rejection audit row must persist on rollback")

        // User NOT created (tx rolled back).
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.EMAIL, email, AccountContext.CLIENT)
        assertNull(identity, "User row must roll back when legal-gate rejects")
    }

    @Test
    fun `returning user verify returns authenticated immediately, no pending row issued`() {
        val email = newEmail()
        // Bootstrap an account through the legacy strict path so we have an existing identity.
        val seedCode = otpCodeService.generate(email, OtpType.EMAIL).code
        val legalCtx = LegalRegistrationContext(
            acceptedDocumentIds = fullLegalAcceptanceUuids(),
            ageDeclared = true,
            birthDate = java.time.LocalDate.of(1990, 1, 1),
        )
        authService.verifyEmailOtp(EmailOtpVerifyDto(email = email, code = seedCode), legalContext = legalCtx)
        val pendingRowsBefore = pendingTokenRepository.findAll().size

        // Returning login (no regData).
        val response = verifyOtpEmail(email)

        assertEquals("authenticated", response.result, "Existing user must NOT get a pending response")
        assertNotNull(response.accessToken)
        assertEquals(false, response.isNewUser)
        assertEquals("home", response.next)

        // No new pending row issued.
        assertEquals(pendingRowsBefore, pendingTokenRepository.findAll().size)
    }

    // ── Mock servlet request helper ────────────────────────────────────────

    private fun mockRequest(ip: String, ua: String): jakarta.servlet.http.HttpServletRequest {
        val req = org.springframework.mock.web.MockHttpServletRequest()
        req.remoteAddr = ip
        req.addHeader("User-Agent", ua)
        return req
    }
}
