package com.qlee.auth

import com.qlee.auth.dto.OtpVerifyDto
import com.qlee.auth.dto.RefreshRequestDto
import com.qlee.security.JwtService
import com.qlee.testUser
import com.qlee.users.entity.RefreshToken
import com.qlee.users.entity.User
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import com.qlee.users.enums.Role
import com.qlee.users.repository.RefreshTokenRepository
import com.qlee.users.repository.UserAuthIdentityRepository
import com.qlee.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.security.authentication.BadCredentialsException
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AuthServiceTest {

    @Mock lateinit var otpService: OtpService
    @Mock lateinit var jwtService: JwtService
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository

    private lateinit var authService: AuthService

    private val refreshTokenExpiration = 2_592_000_000L // 30 days

    @BeforeEach
    fun setUp() {
        authService = AuthService(
            otpService,
            jwtService,
            userRepository,
            userAuthIdentityRepository,
            refreshTokenRepository,
            refreshTokenExpiration,
        )
    }

    @Test
    fun `requestOtp delegates to otpService`() {
        authService.requestOtp("+79991234567")

        verify(otpService).sendOtp("+79991234567")
    }

    @Test
    fun `verifyOtpAndAuthenticate returns tokens for existing user`() {
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991234567", verified = true)
        val dto = OtpVerifyDto(identifier = "+79991234567", code = "0000", deviceId = "device1")

        whenever(otpService.verifyOtp("+79991234567", "0000")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(identity)
        whenever(jwtService.generateAccessToken(user)).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyOtpAndAuthenticate(dto)

        assertEquals("access-token", result.accessToken)
        assertNotNull(result.refreshToken)
        verify(refreshTokenRepository).save(any<RefreshToken>())
    }

    @Test
    fun `verifyOtpAndAuthenticate creates new user when not found`() {
        val dto = OtpVerifyDto(identifier = "+79991234567", code = "0000")
        val newUser = testUser()

        whenever(otpService.verifyOtp("+79991234567", "0000")).thenReturn(true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(newUser)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
        whenever(jwtService.generateAccessToken(newUser)).thenReturn("access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = authService.verifyOtpAndAuthenticate(dto)

        assertEquals("access-token", result.accessToken)
        verify(userRepository).save(any<User>())
        verify(userAuthIdentityRepository).save(any<UserAuthIdentity>())
    }

    @Test
    fun `verifyOtpAndAuthenticate throws on invalid OTP`() {
        val dto = OtpVerifyDto(identifier = "+79991234567", code = "9999")
        whenever(otpService.verifyOtp("+79991234567", "9999")).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            authService.verifyOtpAndAuthenticate(dto)
        }
    }

    @Test
    fun `refresh returns new tokens for valid refresh token`() {
        val user = testUser()
        val tokenHash = authService.run {
            val raw = generateRawToken()
            // Compute hash the same way AuthService does
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .let { java.util.Base64.getEncoder().encodeToString(it) }
        }
        // We'll use any() to match since we can't predict the hash
        val refreshToken = RefreshToken(
            user = user,
            tokenHash = "some-hash",
            deviceId = "device1",
            expiresAt = Instant.now().plusSeconds(3600),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(refreshToken)
        whenever(jwtService.generateAccessToken(user)).thenReturn("new-access-token")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val dto = RefreshRequestDto(refreshToken = "raw-refresh-token")
        val result = authService.refresh(dto)

        assertEquals("new-access-token", result.accessToken)
        assertNotNull(result.refreshToken)
        verify(refreshTokenRepository).delete(refreshToken)
        verify(refreshTokenRepository).save(any<RefreshToken>())
    }

    @Test
    fun `refresh throws on invalid refresh token`() {
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)

        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(RefreshRequestDto(refreshToken = "invalid"))
        }
    }

    @Test
    fun `refresh throws on expired refresh token`() {
        val user = testUser()
        val expiredToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            expiresAt = Instant.now().minusSeconds(3600),
        )

        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(expiredToken)

        assertThrows(BadCredentialsException::class.java) {
            authService.refresh(RefreshRequestDto(refreshToken = "expired-token"))
        }
        verify(refreshTokenRepository).delete(expiredToken)
    }

    @Test
    fun `generateRawToken returns non-empty base64 string`() {
        val token = authService.generateRawToken()
        assertNotNull(token)
        assertTrue(token.isNotBlank())
    }

    @Test
    fun `generateRawToken produces unique tokens`() {
        val tokens = (1..100).map { authService.generateRawToken() }.toSet()
        assertEquals(100, tokens.size)
    }
}
