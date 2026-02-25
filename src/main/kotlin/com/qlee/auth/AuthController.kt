package com.qlee.auth

import com.qlee.auth.dto.OtpRequestDto
import com.qlee.auth.dto.OtpVerifyDto
import com.qlee.auth.dto.RefreshRequestDto
import com.qlee.auth.dto.TelegramAuthDto
import com.qlee.auth.dto.TokenResponseDto
import com.qlee.common.response.ApiResponse
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authService: AuthService,
    private val telegramAuthService: TelegramAuthService,
) {
    @PostMapping("/otp/request")
    fun requestOtp(@Valid @RequestBody dto: OtpRequestDto): ResponseEntity<ApiResponse<Unit>> {
        authService.requestOtp(dto.identifier)
        return ResponseEntity.ok(ApiResponse.success(Unit, "OTP sent"))
    }

    @PostMapping("/otp/verify")
    fun verifyOtp(@Valid @RequestBody dto: OtpVerifyDto): ResponseEntity<ApiResponse<TokenResponseDto>> {
        val tokens = authService.verifyOtpAndAuthenticate(dto)
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/telegram")
    fun telegramAuth(@Valid @RequestBody dto: TelegramAuthDto): ResponseEntity<ApiResponse<TokenResponseDto>> {
        val tokens = telegramAuthService.authenticate(dto)
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/refresh")
    fun refresh(@Valid @RequestBody dto: RefreshRequestDto): ResponseEntity<ApiResponse<TokenResponseDto>> {
        val tokens = authService.refresh(dto)
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }
}
