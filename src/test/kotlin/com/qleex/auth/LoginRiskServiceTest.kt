package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.common.config.AppUrlProperties
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.security.ClientIpResolver
import com.qleex.testUser
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoginRiskServiceTest {

    private val userRepository: UserRepository = mock()
    private val identityRepository: UserAuthIdentityRepository = mock()
    private val geoIpResolver: GeoIpResolver = mock()
    private val clientIpResolver: ClientIpResolver = mock()
    private val auditService: AuditService = mock()
    private val lifecycleEmailService: LifecycleEmailService = mock()
    private val request: HttpServletRequest = mock()

    private val now = Instant.parse("2026-06-05T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")

    private fun service(enabled: Boolean) = LoginRiskService(
        userRepository, identityRepository, geoIpResolver, clientIpResolver, auditService, lifecycleEmailService,
        AppUrlProperties(), com.qleex.auth.StaffAuthProperties(loginRiskAlertsEnabled = enabled), SimpleMeterRegistry(), clock,
    )

    @Test
    fun `disabled flag — no DB access, no alert`() {
        service(enabled = false).evaluate(userId, request)
        verify(userRepository, never()).findById(any())
    }

    @Test
    fun `new location — audits, alerts, records new geo`() {
        val user = testUser(id = userId).apply { lastLoginGeonameId = 100L; lastLoginAt = now.minus(Duration.ofHours(2)) }
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.9")
        whenever(geoIpResolver.resolve(eq("203.0.113.9"), eq(request))).thenReturn(GeoIpResolver.Resolution.FromHeader(200L))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        service(enabled = true).evaluate(userId, request)

        verify(userRepository).save(user)
        assertEquals(200L, user.lastLoginGeonameId)
        assertEquals(now, user.lastLoginAt)
        verify(auditService).log(
            action = eq("STAFF_LOGIN_RISK"), actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(), entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(), ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(), reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `rapid relocation — new city within the window alerts at HIGH severity`() {
        val user = testUser(id = userId).apply { lastLoginGeonameId = 100L; lastLoginAt = now.minus(Duration.ofHours(1)) }
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.9")
        whenever(geoIpResolver.resolve(any(), any())).thenReturn(GeoIpResolver.Resolution.FromHeader(200L))
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(
            listOf(
                com.qleex.users.entity.UserAuthIdentity(
                    user = user, provider = com.qleex.users.enums.AuthProvider.EMAIL,
                    providerUserId = "staff@qleex.com", verified = true,
                    accountContext = com.qleex.auth.AccountContext.CLIENT,
                ),
            ),
        )

        service(enabled = true).evaluate(userId, request)

        verify(lifecycleEmailService).sendSecurityIncident(eq("staff@qleex.com"), any(), any(), eq("HIGH"), any(), any())
    }

    @Test
    fun `same location — advances timestamp, no alert email`() {
        val user = testUser(id = userId).apply { lastLoginGeonameId = 100L; lastLoginAt = now.minus(Duration.ofHours(2)) }
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.9")
        whenever(geoIpResolver.resolve(any(), any())).thenReturn(GeoIpResolver.Resolution.FromHeader(100L))

        service(enabled = true).evaluate(userId, request)

        verify(lifecycleEmailService, never()).sendSecurityIncident(any(), any(), any(), any(), any(), any())
        assertEquals(now, user.lastLoginAt)
    }

    @Test
    fun `first login (no prior geo) — records baseline, no alert`() {
        val user = testUser(id = userId) // lastLoginGeonameId null
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.9")
        whenever(geoIpResolver.resolve(any(), any())).thenReturn(GeoIpResolver.Resolution.FromHeader(100L))

        service(enabled = true).evaluate(userId, request)

        verify(lifecycleEmailService, never()).sendSecurityIncident(any(), any(), any(), any(), any(), any())
        assertEquals(100L, user.lastLoginGeonameId)
    }

    @Test
    fun `geo resolver throws — fails open (no exception propagates)`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(testUser(id = userId)))
        whenever(clientIpResolver.resolve(request)).thenThrow(RuntimeException("boom"))
        // Must not throw.
        service(enabled = true).evaluate(userId, request)
    }
}
