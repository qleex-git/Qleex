package com.qlee.auth

import tools.jackson.databind.ObjectMapper
import com.qlee.auth.dto.OtpRequestDto
import com.qlee.auth.dto.OtpVerifyDto
import com.qlee.auth.dto.RefreshRequestDto
import com.qlee.auth.dto.TelegramAuthDto
import com.qlee.auth.dto.TokenResponseDto
import com.qlee.security.JwtAuthFilter
import com.qlee.security.JwtService
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@WebMvcTest(AuthController::class)
@AutoConfigureMockMvc(addFilters = false)
class AuthControllerTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper

    @MockitoBean lateinit var authService: AuthService
    @MockitoBean lateinit var telegramAuthService: TelegramAuthService
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @Test
    fun `POST otp request returns success`() {
        val dto = OtpRequestDto(identifier = "+79991234567")

        mockMvc.perform(
            post("/api/v1/auth/otp/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.message").value("OTP sent"))

        verify(authService).requestOtp("+79991234567")
    }

    @Test
    fun `POST otp request returns 400 for blank identifier`() {
        mockMvc.perform(
            post("/api/v1/auth/otp/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"identifier":""}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `POST otp verify returns tokens with isNewUser false for existing user`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = false)
        whenever(authService.verifyOtpAndAuthenticate(any())).thenReturn(tokens)

        val dto = OtpVerifyDto(identifier = "+79991234567", code = "0000")
        mockMvc.perform(
            post("/api/v1/auth/otp/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
            .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.data.newUser").value(false))
    }

    @Test
    fun `POST otp verify returns isNewUser true for new user`() {
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = true)
        whenever(authService.verifyOtpAndAuthenticate(any())).thenReturn(tokens)

        val dto = OtpVerifyDto(identifier = "+79990000000", code = "0000")
        mockMvc.perform(
            post("/api/v1/auth/otp/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.newUser").value(true))
    }

    @Test
    fun `POST otp verify returns 401 on bad credentials`() {
        whenever(authService.verifyOtpAndAuthenticate(any()))
            .thenThrow(BadCredentialsException("Invalid OTP code"))

        val dto = OtpVerifyDto(identifier = "+79991234567", code = "9999")
        mockMvc.perform(
            post("/api/v1/auth/otp/verify")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.error").value("Invalid OTP code"))
    }

    @Test
    fun `POST telegram auth returns tokens`() {
        val tokens = TokenResponseDto(accessToken = "tg-access", refreshToken = "tg-refresh")
        whenever(telegramAuthService.authenticate(any())).thenReturn(tokens)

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
        whenever(telegramAuthService.authenticate(any()))
            .thenThrow(BadCredentialsException("Invalid Telegram initData signature"))

        val dto = TelegramAuthDto(initData = "invalid-data")
        mockMvc.perform(
            post("/api/v1/auth/telegram")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.success").value(false))
    }

    @Test
    fun `POST refresh returns new tokens`() {
        val tokens = TokenResponseDto(accessToken = "new-access", refreshToken = "new-refresh")
        whenever(authService.refresh(any())).thenReturn(tokens)

        val dto = RefreshRequestDto(refreshToken = "old-refresh")
        mockMvc.perform(
            post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(dto))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.accessToken").value("new-access"))
            .andExpect(jsonPath("$.data.refreshToken").value("new-refresh"))
    }

    @Test
    fun `POST refresh returns 401 on invalid token`() {
        whenever(authService.refresh(any()))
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
}
