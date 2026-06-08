package com.qleex.auth

import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.OAuthLoginDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RegistrationDataDto
import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.legal.LegalRegistrationContext
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.security.TurnstileService
import com.qleex.users.enums.Gender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.nullableArgumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper
import java.time.LocalDate
import java.util.UUID
import java.util.stream.Stream

/**
 * Guardrail 1 HTTP wire-up matrix: 6 first-time-create endpoints × 5
 * missing/malformed `registrationData` scenarios = 30 cases.
 *
 * The legal-gate VALIDATION logic itself lives in [com.qleex.legal.LegalGateService]
 * and is covered exhaustively by `LegalGateServiceTest`. This test covers a
 * different axis: that the *controller* on every entry point
 *
 *   1. wraps `registrationData` into a [LegalRegistrationContext] without
 *      dropping fields,
 *   2. forwards that context to the underlying service unchanged, and
 *   3. translates the gate's [BusinessRuleException] into HTTP 409 with
 *      the expected `ApiResponse.error` envelope.
 *
 * A future regression where someone adds a 7th endpoint or removes the
 * `registrationData` plumbing on an existing one is detected here, not
 * just at integration-test time.
 *
 * Endpoints under test:
 *   - POST /api/v1/auth/phone/verify
 *   - POST /api/v1/auth/email/verify
 *   - POST /api/v1/auth/telegram        (Mini App initData)
 *   - POST /api/v1/auth/telegram/verify (deep-link OTP)
 *   - POST /api/v1/auth/google
 *   - POST /api/v1/auth/apple
 *
 * Scenarios per endpoint (mirroring `LegalGateService` defect classes):
 *   - MISSING_BUNDLE      — `registrationData = null` → controller forwards `null`
 *   - EMPTY_ACCEPTANCES   — `acceptances = null, ageDeclared = true`
 *   - AGE_DECLINED        — bundle with full acceptances, `ageDeclared = false`
 *   - PARTIAL_ACCEPTANCES — only TERMS in list, ageDeclared = true
 *   - SUBAGE_BIRTHDATE    — full bundle, `birthDate = today - 10y`
 */
@WebMvcTest(AuthController::class)
@AutoConfigureMockMvc(addFilters = false)
@org.springframework.context.annotation.Import(AuthControllerLegalGateTest.TestBeans::class)
class AuthControllerLegalGateTest {

    // WebMvcTest slices don't auto-discover the @Component PhoneAuthFeatureFlag
    // or a MeterRegistry — provide both as real beans here. Flag stays ON so
    // existing phone-path tests behave as before this change.
    @org.springframework.boot.test.context.TestConfiguration
    class TestBeans {
        @org.springframework.context.annotation.Bean
        fun meterRegistry(): io.micrometer.core.instrument.MeterRegistry =
            io.micrometer.core.instrument.simple.SimpleMeterRegistry()

        @org.springframework.context.annotation.Bean
        fun phoneAuthFlag(): PhoneAuthFeatureFlag =
            PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true))

        @org.springframework.context.annotation.Bean
        fun magicLinkFlag(): com.qleex.auth.magiclink.MagicLinkFeatureFlag =
            com.qleex.auth.magiclink.MagicLinkFeatureFlag(com.qleex.auth.magiclink.MagicLinkProperties(enabled = true))
    }

    @Autowired lateinit var mockMvc: MockMvc

    @Autowired lateinit var objectMapper: ObjectMapper

    @MockitoBean lateinit var authService: AuthService

    @MockitoBean lateinit var staffPasswordService: com.qleex.auth.staff.StaffPasswordService

    @MockitoBean lateinit var telegramAuthService: TelegramAuthService

    @MockitoBean lateinit var googleOAuthService: GoogleOAuthService

    @MockitoBean lateinit var appleOAuthService: AppleOAuthService

    @MockitoBean lateinit var telegramLoginService: TelegramLoginService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var turnstileService: TurnstileService

    @MockitoBean lateinit var captchaService: com.qleex.security.CaptchaService

    @MockitoBean lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    @MockitoBean lateinit var auditService: com.qleex.audit.AuditService

    @MockitoBean lateinit var loginRiskService: com.qleex.auth.LoginRiskService

    @BeforeEach
    fun setUp() {
        whenever(turnstileService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
        whenever(captchaService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
    }

    /**
     * Asserts the controller wrapped the inbound bundle (or absence thereof)
     * into a [LegalRegistrationContext] whose fields equal the inbound DTO
     * field-for-field.
     */
    private fun assertContextMatches(actual: LegalRegistrationContext?, scenario: Scenario) {
        when (scenario) {
            Scenario.MISSING_BUNDLE -> {
                assert(actual == null) { "Expected legalContext=null when registrationData absent, got $actual" }
            }
            else -> {
                val expected = scenario.bundle()!!
                requireNotNull(actual) { "Expected non-null legalContext for scenario $scenario" }
                assert(actual.acceptedDocumentIds == (expected.acceptances ?: emptyList<UUID>())) {
                    "acceptedDocumentIds mismatch: expected ${expected.acceptances} got ${actual.acceptedDocumentIds}"
                }
                assert(actual.ageDeclared == (expected.ageDeclared ?: false)) {
                    "ageDeclared mismatch: expected ${expected.ageDeclared} got ${actual.ageDeclared}"
                }
                assert(actual.birthDate == expected.birthDate) {
                    "birthDate mismatch: expected ${expected.birthDate} got ${actual.birthDate}"
                }
                assert(actual.gender == expected.gender) {
                    "gender mismatch: expected ${expected.gender} got ${actual.gender}"
                }
            }
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/phone/verify")
    inner class PhoneVerify {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = PhoneOtpVerifyDto(
                phone = "+79991234567",
                code = "123456",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/phone/verify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(authService).verifyPhoneOtp(any(), any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/email/verify")
    inner class EmailVerify {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(authService.verifyEmailOtp(any(), any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = EmailOtpVerifyDto(
                email = "user@example.com",
                code = "123456",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/email/verify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(authService).verifyEmailOtp(any(), any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/telegram (Mini App)")
    inner class TelegramMiniApp {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(telegramAuthService.authenticate(any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = TelegramAuthDto(
                initData = "user=test&hash=abc",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/telegram")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(telegramAuthService).authenticate(any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/telegram/verify (deep-link)")
    inner class TelegramDeepLink {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(telegramLoginService.verify(any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = TelegramLoginVerifyDto(
                sessionToken = "session-token-xyz",
                code = "123456",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/telegram/verify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(telegramLoginService).verify(any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/google")
    inner class GoogleOAuth {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(googleOAuthService.authenticate(any(), any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = OAuthLoginDto(
                idToken = "fake-google-id-token",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/google")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(googleOAuthService).authenticate(any(), any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    @Nested
    @DisplayName("POST /api/v1/auth/apple")
    inner class AppleOAuth {
        @ParameterizedTest(name = "{0} → 409 + context forwarded")
        @MethodSource("com.qleex.auth.AuthControllerLegalGateTest#scenarios")
        fun rejects(scenario: Scenario) {
            whenever(appleOAuthService.authenticate(any(), any(), anyOrNull()))
                .thenThrow(BusinessRuleException("gate failure: $scenario"))

            val dto = OAuthLoginDto(
                idToken = "fake-apple-id-token",
                registrationData = scenario.bundle(),
            )
            mockMvc.perform(
                post("/api/v1/auth/apple")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(dto)),
            )
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value("gate failure: $scenario"))

            val captor = nullableArgumentCaptor<LegalRegistrationContext>()
            verify(appleOAuthService).authenticate(any(), any(), captor.capture())
            assertContextMatches(captor.firstValue, scenario)
        }
    }

    /**
     * Bonus sanity check on the controller's `buildLegalContext` helper:
     * when `registrationData.ageDeclared` is explicitly `null`, the
     * controller must coerce to `false` (the safe default — never assume
     * the user implicitly declared 18+).
     */
    @Test
    fun `ageDeclared=null is coerced to false in built context`() {
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenThrow(BusinessRuleException("coerce-test"))

        val dto = PhoneOtpVerifyDto(
            phone = "+79991234567",
            code = "123456",
            registrationData = RegistrationDataDto(
                acceptances = mandatoryDocIds(),
                ageDeclared = null,
            ),
        )
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto)),
        )
            .andExpect(status().isConflict)

        val captor = nullableArgumentCaptor<LegalRegistrationContext>()
        verify(authService).verifyPhoneOtp(any(), any(), captor.capture())
        val ctx = requireNotNull(captor.firstValue) { "Expected non-null context" }
        assert(!ctx.ageDeclared) { "Expected ageDeclared=false (coerced from null), got ${ctx.ageDeclared}" }
    }

    enum class Scenario {
        MISSING_BUNDLE,
        EMPTY_ACCEPTANCES,
        AGE_DECLINED,
        PARTIAL_ACCEPTANCES,
        SUBAGE_BIRTHDATE,
        ;

        fun bundle(): RegistrationDataDto? = when (this) {
            MISSING_BUNDLE -> null
            EMPTY_ACCEPTANCES -> RegistrationDataDto(
                acceptances = null,
                ageDeclared = true,
            )
            AGE_DECLINED -> RegistrationDataDto(
                acceptances = mandatoryDocIds(),
                ageDeclared = false,
            )
            PARTIAL_ACCEPTANCES -> RegistrationDataDto(
                acceptances = listOf(TERMS_DOC_ID),
                ageDeclared = true,
            )
            SUBAGE_BIRTHDATE -> RegistrationDataDto(
                acceptances = mandatoryDocIds(),
                ageDeclared = true,
                gender = Gender.NOT_SPECIFIED,
                birthDate = LocalDate.now().minusYears(10),
            )
        }
    }

    companion object {
        private val TERMS_DOC_ID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val PRIVACY_DOC_ID = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private val PD_CONSENT_DOC_ID = UUID.fromString("00000000-0000-0000-0000-000000000003")
        private val AGE_DECLARATION_DOC_ID = UUID.fromString("00000000-0000-0000-0000-000000000004")

        private fun mandatoryDocIds(): List<UUID> =
            listOf(TERMS_DOC_ID, PRIVACY_DOC_ID, PD_CONSENT_DOC_ID, AGE_DECLARATION_DOC_ID)

        @JvmStatic
        fun scenarios(): Stream<Arguments> = Scenario.entries
            .map { Arguments.of(it) }
            .stream()
    }
}
