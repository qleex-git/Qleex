package com.qleex.auth

import com.qleex.security.JwtService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Access token обязан нести ту же поверхность (`srf`), что и его refresh token.
 * До 2026-09-25 вход по телефону/email/magic-link/регистрации выпускал AT без неё,
 * и JwtAuthFilter пропускал такой токен на любую поверхность.
 */
class AccessTokensTest {

    @Test
    fun `access token carries the refresh token's session and surface`() {
        val jwtService: JwtService = mock()
        val user: User = mock()
        val sessionId = UUID.randomUUID()
        val rt = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = null,
            expiresAt = Instant.now().plusSeconds(60),
            sessionId = sessionId,
            surface = "MASTER",
            createdAt = Instant.now(),
        )
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")

        assertEquals("at", jwtService.accessTokenFor(user, rt))
        verify(jwtService).generateAccessToken(user, sessionId, AuthSurface.MASTER)
    }

    @Test
    fun `no login or rotation path mints an access token by hand`() {
        // Любой ручной generateAccessToken рядом с сохранённым RT рискует снова
        // потерять поверхность — все пути идут через accessTokenFor.
        val allowed = setOf(
            "security/JwtService.kt", // the definition
            "auth/AccessTokens.kt", // the one sanctioned caller
            "config/TestDataController.kt", // e2e-profile-only test fixture, no RT
        )
        val root = File("src/main/kotlin/com/qleex")
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("generateAccessToken(") }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filterNot { it in allowed }
            .toList()
        assertTrue(offenders.isEmpty(), "Mint ATs via JwtService.accessTokenFor: $offenders")
    }
}
