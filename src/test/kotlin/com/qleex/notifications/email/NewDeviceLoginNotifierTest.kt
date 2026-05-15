package com.qleex.notifications.email

import com.qleex.common.config.AppUrlProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Behavioural contract for [NewDeviceLoginNotifier]:
 *  - Skip-fast precondition matrix (no deviceId, no email, count!=1).
 *  - Send fires exactly when count==1 (just-saved is the only RT for this device).
 *  - UA parser handles common platform/browser combos + degrades on null/empty.
 *  - DB error → fail-OPEN (no email, error counter).
 */
class NewDeviceLoginNotifierTest {

    private val refreshTokenRepository: RefreshTokenRepository = mock()
    private val userAuthIdentityRepository: UserAuthIdentityRepository = mock()
    private val lifecycleEmailService: LifecycleEmailService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-14T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val appUrls = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )

    private val user = testUser(id = UUID.fromString("11111111-1111-1111-1111-111111111111"))

    private val suspiciousActivitySignals: SuspiciousActivitySignals = org.mockito.kotlin.mock()

    private val notifier = NewDeviceLoginNotifier(
        refreshTokenRepository = refreshTokenRepository,
        userAuthIdentityRepository = userAuthIdentityRepository,
        lifecycleEmailService = lifecycleEmailService,
        appUrlProperties = appUrls,
        meterRegistry = meterRegistry,
        clock = clock,
        suspiciousActivitySignals = suspiciousActivitySignals,
    )

    private val verifiedEmailIdentity = UserAuthIdentity(
        user = user,
        provider = AuthProvider.EMAIL,
        providerUserId = "alice@example.com",
        verified = true,
    )

    @BeforeEach
    fun setUp() {
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedEmailIdentity)
        whenever(lifecycleEmailService.sendNewDeviceLogin(any(), any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `skip — no deviceId means count check + send never fire`() {
        notifier.notifyIfFirstLogin(user, deviceId = null, clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(refreshTokenRepository, never()).countByUserIdAndDeviceId(any(), any())
        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_no_device_id").count())
    }

    @Test
    fun `skip — no verified email identity means no send`() {
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(null)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(refreshTokenRepository, never()).countByUserIdAndDeviceId(any(), any())
        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `skip — count greater than 1 means recurring device`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(5L)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_recurring_device").count())
    }

    @Test
    fun `skip — count zero treated as race not as new device (no false-positive spam)`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(0L)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_count_zero_race").count())
    }

    @Test
    fun `send — count exactly 1 fires the email with the expected device + location labels`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(1L)

        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "203.0.113.5",
            userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1",
            geonameHeader = null, // no geo header → IP-only fallback
        )

        verify(lifecycleEmailService).sendNewDeviceLogin(
            to = eq("alice@example.com"),
            locale = any(),
            deviceLabel = eq("iPhone · Safari"),
            locationLabel = eq("IP: 203.0.113.5"),
            signInAt = eq(now),
            recoveryUrl = eq("https://qleex.com/profile/security"),
        )
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "sent").count())
        // PR-36 §9.3 row 2 — also writes the Redis marker so a subsequent
        // requestChange within 10 min can detect the device-change →
        // email-change account-takeover sequence.
        verify(suspiciousActivitySignals).markNewDeviceLogin(eq(user.id!!))
    }

    @Test
    fun `count error — fail-OPEN, no email, no rethrow`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(any(), any())).thenThrow(RuntimeException("DB blip"))

        // Critical UX property: a transient DB error must NOT spam alerts NOR throw
        // back to the caller (caller is the auth response thread).
        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_count_error").count())
    }

    @Test
    fun `send — geoname header resolves to city name in location label`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(1L)

        val moscowGeonameId = 524901L // CityRegistry: "moscow" → 524901L (verified at fixture seed time)
        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "203.0.113.5",
            userAgent = "Mozilla/5.0 (Windows NT 10.0) Chrome/120.0",
            geonameHeader = moscowGeonameId,
        )

        verify(lifecycleEmailService).sendNewDeviceLogin(
            to = eq("alice@example.com"),
            locale = any(),
            deviceLabel = any(),
            // Pin the format string — a regression that drops either the city name
            // or the IP suffix would surface immediately. The IP-only fallback
            // (no geoname header) is exercised by the prior happy-path test.
            locationLabel = eq("Москва (IP: 203.0.113.5)"),
            signInAt = any(),
            recoveryUrl = any(),
        )
    }

    @Test
    fun `parseUserAgentLabel — common platforms and browsers`() {
        // Order matters in the parser (Edge contains Chrome, Chrome contains Safari) — pin
        // the precedence here so a future refactor that flips order surfaces immediately.
        assertEquals(
            "iPhone · Safari",
            notifier.parseUserAgentLabel("Mozilla/5.0 (iPhone) AppleWebKit Safari/604.1"),
        )
        assertEquals(
            "Android · Chrome",
            notifier.parseUserAgentLabel("Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/120.0"),
        )
        assertEquals(
            "Windows · Edge",
            notifier.parseUserAgentLabel("Mozilla/5.0 (Windows NT 10.0) Chrome/120.0 Safari/537.36 Edg/120.0"),
        )
        assertEquals(
            "Mac · Firefox",
            notifier.parseUserAgentLabel("Mozilla/5.0 (Macintosh; Intel Mac OS X 13.0) Gecko/20100101 Firefox/121.0"),
        )
        // Degraded paths
        assertEquals("Неизвестное устройство", notifier.parseUserAgentLabel(null))
        assertEquals("Неизвестное устройство", notifier.parseUserAgentLabel(""))
        assertEquals("Устройство · браузер", notifier.parseUserAgentLabel("Some/RareUA bot"))
    }
}
