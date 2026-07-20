package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.dto.EmailOtpRequestDto
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.OAuthLoginDto
import com.qleex.auth.dto.PhoneOtpRequestDto
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.StaffLoginDto
import com.qleex.auth.dto.StaffLoginVerifyDto
import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TelegramLoginIntentResponseDto
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.oauth.OAuthProviderDisabledException
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.security.TurnstileActions
import com.qleex.security.TurnstileService
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import tools.jackson.databind.ObjectMapper

@WebMvcTest(AuthController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(AuthControllerTest.TestBeans::class)
class AuthControllerTest {

    // WebMvcTest slices don't auto-discover @Component classes. We provide
    // real (non-mock) PhoneAuthFeatureFlag + MeterRegistry beans because the
    // controller calls .isEnabled before any test code runs — enabled=true
    // keeps the phone-on path live. Flag-off coverage lives in
    // AuthControllerPhoneFlagOffTest.
    @TestConfiguration
    class TestBeans {
        @Bean fun meterRegistry(): MeterRegistry = SimpleMeterRegistry()
        @Bean fun phoneAuthFlag(): PhoneAuthFeatureFlag = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true))
        @Bean fun magicLinkFlag(): com.qleex.auth.magiclink.MagicLinkFeatureFlag =
            com.qleex.auth.magiclink.MagicLinkFeatureFlag(com.qleex.auth.magiclink.MagicLinkProperties(enabled = true))
    }

    @Autowired lateinit var mockMvc: MockMvc

    @Autowired lateinit var objectMapper: ObjectMapper

    @MockitoBean lateinit var authService: AuthService

    @MockitoBean lateinit var staffPasswordService: com.qleex.auth.staff.StaffPasswordService

    @MockitoBean lateinit var telegramAuthService: TelegramAuthService

    @MockitoBean lateinit var googleOAuthService: GoogleOAuthService

    @MockitoBean lateinit var appleOAuthService: AppleOAuthService

    @MockitoBean lateinit var captchaService: com.qleex.security.CaptchaService

    @MockitoBean lateinit var telegramLoginService: TelegramLoginService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var turnstileService: TurnstileService

    @MockitoBean lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    @MockitoBean lateinit var auditService: AuditService

    @MockitoBean lateinit var loginRiskService: LoginRiskService

    @BeforeEach
    fun setUp() {
        whenever(turnstileService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
        // The controller gates OTP/login on captchaService.verify (a thin wrapper over
        // the configured provider). Stub it to pass so non-captcha assertions run.
        whenever(captchaService.verify(anyOrNull(), anyOrNull(), any())).thenReturn(true)
    }

    // Phone OTP tests

    @Test
    fun `POST phone request returns success with delivery info`() {
        val response = PhoneOtpResponseDto(
            deliveryChannel = DeliveryChannel.TELEGRAM,
            cooldownSeconds = 60,
            expiresInSeconds = 300,
        )
        whenever(authService.requestPhoneOtp(eq("+79991234567"), any())).thenReturn(response)

        val dto = PhoneOtpRequestDto(phone = "+79991234567")
        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.message").value("OTP sent"))
            .andExpect(jsonPath("$.data.deliveryChannel").value("TELEGRAM"))
            .andExpect(jsonPath("$.data.cooldownSeconds").value(60))
            .andExpect(jsonPath("$.data.expiresInSeconds").value(300))

        verify(authService).requestPhoneOtp(eq("+79991234567"), eq(DeliveryChannel.TELEGRAM))
    }

    @Test
    fun `POST phone request with SMS channel`() {
        val response = PhoneOtpResponseDto(
            deliveryChannel = DeliveryChannel.SMS,
            cooldownSeconds = 60,
            expiresInSeconds = 300,
        )
        whenever(authService.requestPhoneOtp(eq("+79991234567"), eq(DeliveryChannel.SMS))).thenReturn(response)

        val dto = PhoneOtpRequestDto(phone = "+79991234567", channel = DeliveryChannel.SMS)
        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.deliveryChannel").value("SMS"))

        verify(authService).requestPhoneOtp(eq("+79991234567"), eq(DeliveryChannel.SMS))
    }

    @Test
    fun `POST logout returns 200 and revokes the session`() {
        whenever(authService.logout(any())).thenReturn(true)

        mockMvc.perform(
            post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(RefreshRequestDto(refreshToken = "raw-rt")))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(authService).logout("raw-rt")
    }

    @Test
    fun `POST logout returns the SAME 200 for an unknown token — never an existence oracle`() {
        // The response must not differ by whether the token matched a live row,
        // or the endpoint becomes a probe for which RTs are still valid.
        whenever(authService.logout(any())).thenReturn(false)

        mockMvc.perform(
            post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(RefreshRequestDto(refreshToken = "garbage")))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data").doesNotExist())
    }

    @Test
    fun `POST logout rejects a blank refreshToken (400)`() {
        mockMvc.perform(
            post("/api/v1/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"refreshToken":""}""")
        )
            .andExpect(status().isBadRequest)

        verify(authService, never()).logout(any())
    }

    @Test
    fun `POST phone verify returns tokens`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = false)
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
            .andExpect(jsonPath("$.data.newUser").value(false))
    }

    @Test
    fun `POST phone verify returns 401 on bad credentials`() {
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenThrow(BadCredentialsException("Invalid OTP code"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "000000")
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Invalid OTP code"))
    }

    @Test
    fun `POST phone request returns 409 when rate limited`() {
        whenever(authService.requestPhoneOtp(any(), any()))
            .thenThrow(BusinessRuleException("Too many OTP requests"))

        val dto = PhoneOtpRequestDto(phone = "+79991234567")
        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value("Too many OTP requests"))
    }

    // Email OTP tests

    @Test
    fun `POST email request returns success`() {
        val dto = EmailOtpRequestDto(email = "user@example.com")

        mockMvc.perform(
            post("/api/v1/auth/email/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.message").value("OTP sent"))

        verify(authService).requestEmailOtp("user@example.com")
    }

    @Test
    fun `POST email verify returns tokens`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = true)
        whenever(authService.verifyEmailOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "name"))

        val dto = EmailOtpVerifyDto(email = "user@example.com", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/email/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.newUser").value(true))
    }

    @Test
    fun `POST email verify returns 401 on bad credentials`() {
        whenever(authService.verifyEmailOtp(any(), any(), anyOrNull()))
            .thenThrow(BadCredentialsException("Invalid OTP code"))

        val dto = EmailOtpVerifyDto(email = "user@example.com", code = "000000")
        mockMvc.perform(
            post("/api/v1/auth/email/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `POST email request returns 400 for invalid email format`() {
        mockMvc.perform(
            post("/api/v1/auth/email/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"not-an-email"}""")
        )
            .andExpect(status().isBadRequest)
    }

    // Telegram Mini App tests

    @Test
    fun `POST telegram auth returns tokens`() {
        val tokens = TokenResponseDto(accessToken = "tg-access", refreshToken = "tg-refresh")
        whenever(telegramAuthService.authenticate(any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = TelegramAuthDto(initData = "user=test&hash=abc")
        mockMvc.perform(
            post("/api/v1/auth/telegram")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.accessToken").value("tg-access"))
    }

    @Test
    fun `POST telegram auth returns 401 on invalid signature`() {
        whenever(telegramAuthService.authenticate(any(), anyOrNull()))
            .thenThrow(BadCredentialsException("Invalid Telegram initData signature"))

        val dto = TelegramAuthDto(initData = "invalid-data")
        mockMvc.perform(
            post("/api/v1/auth/telegram")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
    }

    // Telegram deep-link tests

    @Test
    fun `POST telegram intent returns deep link`() {
        val intent = TelegramLoginIntentResponseDto(
            sessionToken = "abc123",
            deepLink = "https://t.me/QleexBot?start=login_abc123",
            expiresInSeconds = 600,
        )
        whenever(telegramLoginService.createIntent(any())).thenReturn(intent)

        mockMvc.perform(
            post("/api/v1/auth/telegram/intent")
                .contentType(MediaType.APPLICATION_JSON)
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.sessionToken").value("abc123"))
            .andExpect(jsonPath("$.data.deepLink").value("https://t.me/QleexBot?start=login_abc123"))
    }

    @Test
    fun `POST telegram verify returns tokens`() {
        val tokens = TokenResponseDto(accessToken = "tg-access", refreshToken = "tg-refresh", isNewUser = true)
        whenever(telegramLoginService.verify(any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "name"))

        val dto = TelegramLoginVerifyDto(sessionToken = "abc123", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/telegram/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("tg-access"))
            .andExpect(jsonPath("$.data.newUser").value(true))
    }

    @Test
    fun `POST telegram verify returns 401 on invalid session`() {
        whenever(telegramLoginService.verify(any(), anyOrNull()))
            .thenThrow(BadCredentialsException("Session not found"))

        val dto = TelegramLoginVerifyDto(sessionToken = "invalid", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/telegram/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
    }

    // OAuth tests

    @Test
    fun `POST google with disabled provider returns 403`() {
        whenever(googleOAuthService.authenticate(any(), any(), anyOrNull()))
            .thenThrow(OAuthProviderDisabledException("google"))

        val dto = OAuthLoginDto(idToken = "some-id-token")
        mockMvc.perform(
            post("/api/v1/auth/google")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("OAuth provider 'google' is currently disabled"))
    }

    @Test
    fun `POST apple with disabled provider returns 403`() {
        whenever(appleOAuthService.authenticate(any(), any(), anyOrNull()))
            .thenThrow(OAuthProviderDisabledException("apple"))

        val dto = OAuthLoginDto(idToken = "some-id-token")
        mockMvc.perform(
            post("/api/v1/auth/apple")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("OAuth provider 'apple' is currently disabled"))
    }

    // Refresh tests

    @Test
    fun `POST refresh returns new tokens`() {
        val tokens = TokenResponseDto(accessToken = "new-access", refreshToken = "new-refresh")
        whenever(authService.refresh(any(), anyOrNull())).thenReturn(tokens)

        val dto = RefreshRequestDto(refreshToken = "old-refresh")
        mockMvc.perform(
            post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("new-access"))
            .andExpect(jsonPath("$.data.refreshToken").value("new-refresh"))
    }

    @Test
    fun `POST refresh returns 401 on invalid token`() {
        whenever(authService.refresh(any(), anyOrNull()))
            .thenThrow(BadCredentialsException("Invalid refresh token"))

        val dto = RefreshRequestDto(refreshToken = "invalid")
        mockMvc.perform(
            post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.error").value("Invalid refresh token"))
    }

    @Test
    fun `POST refresh returns 409 REFRESH_GRACE_RETRY on benign grace-race`() {
        // A just-rotated RT replayed by the same device inside the leeway window
        // surfaces as 409 + REFRESH_GRACE_RETRY (NOT 401) so the BFF preserves the
        // already-rotated cookie and the client retry recovers.
        whenever(authService.refresh(any(), anyOrNull()))
            .thenThrow(RefreshGraceConflictException())

        val dto = RefreshRequestDto(refreshToken = "racing")
        mockMvc.perform(
            post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.errorCode").value("REFRESH_GRACE_RETRY"))
    }

    // --- Context resolution (I25-A0) ---

    @Test
    fun `POST phone verify with X-Registration-Context MASTER is ignored but Host master resolves MASTER`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = true)
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        // Both header and Host are master — header is ignored, Host drives the result
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .header("X-Registration-Context", "MASTER")
                .header("Host", "master.qleex.com")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))

        verify(authService).verifyPhoneOtp(any(), eq(AccountContext.MASTER), anyOrNull())
    }

    @Test
    fun `POST phone verify without header defaults to CLIENT`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh")
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)

        verify(authService).verifyPhoneOtp(any(), eq(AccountContext.CLIENT), anyOrNull())
    }

    @Test
    fun `POST phone verify with invalid context header is ignored and defaults to CLIENT`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh")
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .header("X-Registration-Context", "INVALID_VALUE")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)

        // X-Registration-Context is ignored; unknown host → CLIENT fallback
        verify(authService).verifyPhoneOtp(any(), eq(AccountContext.CLIENT), anyOrNull())
    }

    @Test
    fun `POST phone verify with Host master qleex com defaults to MASTER`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh")
        whenever(authService.verifyPhoneOtp(any(), any(), anyOrNull()))
            .thenReturn(com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, "home"))

        val dto = PhoneOtpVerifyDto(phone = "+79991234567", code = "123456")
        mockMvc.perform(
            post("/api/v1/auth/phone/verify")
                .header("Host", "master.qleex.com")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)

        verify(authService).verifyPhoneOtp(any(), eq(AccountContext.MASTER), anyOrNull())
    }

    @Test
    fun `POST telegram intent always uses CLIENT regardless of header`() {
        val intent = TelegramLoginIntentResponseDto(
            sessionToken = "abc123",
            deepLink = "https://t.me/QleexBot?start=login_abc123",
            expiresInSeconds = 600,
        )
        whenever(telegramLoginService.createIntent(any())).thenReturn(intent)

        mockMvc.perform(
            post("/api/v1/auth/telegram/intent")
                .header("X-Registration-Context", "MASTER")
                .contentType(MediaType.APPLICATION_JSON)
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.sessionToken").value("abc123"))

        // X-Registration-Context is ignored; no master Host → resolves CLIENT
        verify(telegramLoginService).createIntent(AccountContext.CLIENT)
    }

    // ─── Turnstile per-endpoint action binding (audit-2026-05-09 VB4) ─────────
    //
    // The mock in @BeforeEach accepts any() action, so the controller would
    // also accept "anything" if a future refactor accidentally swapped two
    // action constants. These verify() assertions pin the exact wire string
    // each endpoint claims, so a swap surfaces as a unit-test diff.

    @Test
    fun `POST phone request binds turnstile action PHONE_OTP_REQUEST`() {
        val response = PhoneOtpResponseDto(deliveryChannel = DeliveryChannel.TELEGRAM, cooldownSeconds = 60, expiresInSeconds = 300)
        whenever(authService.requestPhoneOtp(any(), any())).thenReturn(response)
        val dto = PhoneOtpRequestDto(phone = "+79991234567")

        mockMvc.perform(
            post("/api/v1/auth/phone/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto)),
        ).andExpect(status().isOk)

        verify(captchaService).verify(anyOrNull(), anyOrNull(), eq(TurnstileActions.PHONE_OTP_REQUEST))
    }

    @Test
    fun `POST email request binds turnstile action EMAIL_OTP_REQUEST`() {
        val dto = EmailOtpRequestDto(email = "user@example.com")

        mockMvc.perform(
            post("/api/v1/auth/email/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto)),
        ).andExpect(status().isOk)

        verify(captchaService).verify(anyOrNull(), anyOrNull(), eq(TurnstileActions.EMAIL_OTP_REQUEST))
    }

    @Test
    fun `POST staff login binds turnstile action STAFF_LOGIN`() {
        whenever(authService.staffLoginStep1(any(), any(), anyOrNull(), any())).thenReturn(
            com.qleex.auth.StaffLoginStep1Result(otpRequired = true, preAuthToken = "pre-auth"),
        )
        val dto = StaffLoginDto(email = "staff@qleex.com", password = "p4ssword!secure")

        mockMvc.perform(
            post("/api/v1/auth/staff/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto)),
        ).andExpect(status().isOk)

        verify(captchaService).verify(anyOrNull(), anyOrNull(), eq(TurnstileActions.STAFF_LOGIN))
    }

    @Test
    fun `POST staff login verify does NOT gate on captcha (preAuth token authenticates step 2)`() {
        // Regression: step 2 must NOT require a captcha token. Captcha tokens are single-use and the
        // step-1 token is already spent, so the OTP screen sends none — gating here made every verify
        // fail "CAPTCHA не пройдена" before the OTP was checked (users saw "код неверный"). The
        // pre-auth token + OTP authenticate step 2; WebAuthn/recovery step 2 already skip captcha.
        whenever(authService.staffLoginVerify(any(), any(), anyOrNull())).thenReturn(
            com.qleex.auth.StaffLoginVerifyResult(
                tokens = com.qleex.auth.dto.TokenResponseDto(accessToken = "at", refreshToken = "rt"),
                mustChangePassword = false,
                userId = java.util.UUID.randomUUID(),
            ),
        )
        val dto = StaffLoginVerifyDto(preAuthToken = "pre-auth", code = "123456")

        // No X-Turnstile-Token header on purpose — must still succeed.
        mockMvc.perform(
            post("/api/v1/auth/staff/login/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto)),
        ).andExpect(status().isOk)

        // The captcha service must never be consulted for the email-OTP verify action.
        verify(captchaService, never()).verify(anyOrNull(), anyOrNull(), eq(TurnstileActions.STAFF_EMAIL_OTP_VERIFY))
    }
}
