package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.PhoneOtpRequestDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.security.TurnstileService
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.ObjectMapper

// Verifies the disabled-flag behaviour for /auth/phone/request and
// /auth/phone/verify endpoints:
//   - HTTP 404 (anti-enumeration)
//   - Response shape identical for any input
//   - Disabled-hit counter increments per call
//   - Audit event written with masked metadata (no raw IP / phone)
//   - Underlying AuthService.requestPhoneOtp / verifyPhoneOtp NEVER invoked
// The flag-on path is covered by AuthControllerTest.
@WebMvcTest(AuthController::class)
@AutoConfigureMockMvc(addFilters = false)
// A non-blank pepper is required for hashForAudit() to emit ipHash/uaHash
// rather than null — the `writes audit event with hashed metadata` test
// asserts those fields are present. Prod/staging configure it for real
// (validated via OtpCodeService bean wiring); this slice test has no such
// validator, so any non-blank value exercises the HMAC path.
@TestPropertySource(properties = ["app.auth.otp.pepper=test-audit-pepper-0123456789abcdef"])
@Import(
    AuthControllerPhoneFlagOffTest.TestBeans::class,
    com.qleex.common.exception.GlobalExceptionHandler::class,
)
class AuthControllerPhoneFlagOffTest {

    @TestConfiguration
    class TestBeans {
        @Bean fun meterRegistry(): MeterRegistry = SimpleMeterRegistry()
        @Bean fun phoneAuthFlag(): PhoneAuthFeatureFlag = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = false))
        @Bean fun magicLinkFlag(): com.qleex.auth.magiclink.MagicLinkFeatureFlag =
            com.qleex.auth.magiclink.MagicLinkFeatureFlag(com.qleex.auth.magiclink.MagicLinkProperties(enabled = false))
    }

    @Autowired lateinit var mockMvc: MockMvc

    @Autowired lateinit var objectMapper: ObjectMapper

    @Autowired lateinit var meterRegistry: MeterRegistry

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

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var loginRiskService: com.qleex.auth.LoginRiskService

    @BeforeEach
    fun setUp() {
        whenever(clientIpResolver.resolve(any())).thenReturn("10.0.0.42")
        whenever(turnstileService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
        whenever(captchaService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
    }

    @Test
    fun `POST phone request returns 404 when flag disabled`() {
        val body = objectMapper.writeValueAsString(PhoneOtpRequestDto(phone = "+79991234567", channel = null))

        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Not found"))
            .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))

        verify(authService, never()).requestPhoneOtp(any(), any())
    }

    @Test
    fun `POST phone verify returns 404 when flag disabled`() {
        val body = objectMapper.writeValueAsString(
            PhoneOtpVerifyDto(phone = "+79991234567", code = "123456", deviceId = "dev-1", registrationData = null),
        )

        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Not found"))
            .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"))

        verify(authService, never()).verifyPhoneOtp(any(), any(), anyOrNull())
    }

    @Test
    fun `disabled response shape identical for two valid phone bodies`() {
        // Two different but well-formed phone numbers must yield byte-identical
        // 404 envelopes — anti-enumeration. Bean validation runs before the
        // controller method body, so we compare only valid inputs here; the
        // anti-enumeration guarantee for malformed inputs is structural (they
        // 400 before reaching this branch — same as any other endpoint).
        val a = objectMapper.writeValueAsString(PhoneOtpRequestDto(phone = "+79991234567", channel = null))
        val b = objectMapper.writeValueAsString(PhoneOtpRequestDto(phone = "+79990000099", channel = null))

        val r1 = mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(a),
        ).andExpect(status().isNotFound).andReturn()

        val r2 = mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(b),
        ).andExpect(status().isNotFound).andReturn()

        assertThat(r1.response.contentAsString).isEqualTo(r2.response.contentAsString)
    }

    @Test
    fun `disabled-hit counter increments per request`() {
        val body = objectMapper.writeValueAsString(PhoneOtpRequestDto(phone = "+79991234567", channel = null))

        repeat(3) {
            mockMvc.perform(
                post("/api/v1/auth/phone/request")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body),
            ).andExpect(status().isNotFound)
        }

        val counter = meterRegistry.counter("auth.phone.disabled_hits", "endpoint", "request")
        assertThat(counter.count()).isEqualTo(3.0)
    }

    @Test
    fun `disabled-hit writes audit event with hashed metadata`() {
        val body = objectMapper.writeValueAsString(PhoneOtpRequestDto(phone = "+79991234567", channel = null))

        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("User-Agent", "TestAgent/1.0"),
        ).andExpect(status().isNotFound)

        val actionCaptor = argumentCaptor<String>()
        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCaptor.capture(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = metadataCaptor.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )

        assertThat(actionCaptor.firstValue).isEqualTo("PHONE_AUTH_DISABLED_HIT")
        val metaJson = metadataCaptor.firstValue
        // Raw IP and phone MUST NOT appear in metadata
        assertThat(metaJson).doesNotContain("10.0.0.42")
        assertThat(metaJson).doesNotContain("+79991234567")
        assertThat(metaJson).contains("\"endpoint\":\"request\"")
        // ipHash and uaHash must be base64 16-char prefixes (not nulls)
        assertThat(metaJson).contains("\"ipHash\":\"")
        assertThat(metaJson).contains("\"uaHash\":\"")
    }
}
