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
import org.mockito.kotlin.anyOrNull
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
        whenever(lifecycleEmailService.sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any()))
            .thenReturn(DeliveryResult.Sent("msg-1"))
    }

    @Test
    fun `skip — no deviceId means count check + send never fire`() {
        notifier.notifyIfFirstLogin(user, deviceId = null, clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(refreshTokenRepository, never()).countByUserIdAndDeviceId(any(), any())
        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_no_device_id").count())
    }

    @Test
    fun `skip — no verified email identity means no send`() {
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(null)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(refreshTokenRepository, never()).countByUserIdAndDeviceId(any(), any())
        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `skip — a row predating this sign-in means a recurring device`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(5L)
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_recurring_device").count())
    }

    @Test
    fun `skip — a re-login that CONTINUED its session must not re-alert (count is 1 again)`() {
        // Regression guard. Session continuation deletes the superseded row and
        // carries its createdAt forward, so a known device is back to exactly ONE
        // row on every re-login. The old count == 1 test read that as "first ever
        // sign-in on this device" and would have mailed a security alert every
        // single time the user logged back in.
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(1L)
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_recurring_device").count())
    }

    @Test
    fun `skip — count zero treated as race not as new device (no false-positive spam)`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(0L)

        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_count_zero_race").count())
    }

    @Test
    fun `send — no row predating this sign-in fires the email with the expected device + location labels`() {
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
            reason = eq(SignInAlertReason.NEW_DEVICE),
            audience = anyOrNull(),
            master = any(),
        )
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "sent").count())
        // PR-36 §9.3 row 2 — also writes the Redis marker so a subsequent
        // requestChange within 10 min can detect the device-change →
        // email-change account-takeover sequence.
        verify(suspiciousActivitySignals).markNewDeviceLogin(eq(user.id!!))
        // PR-37 review LOW-2 — this test path passes geonameHeader=null,
        // so the cluster ops MUST be skipped. Pins the guard against a
        // future refactor that drops the `geonameHeader != null` check.
        verify(suspiciousActivitySignals, never()).recordSignInGeo(any(), any())
    }

    @Test
    fun `count error — fail-OPEN, no email, no rethrow`() {
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(any(), any())).thenThrow(RuntimeException("DB blip"))

        // Critical UX property: a transient DB error must NOT spam alerts NOR throw
        // back to the caller (caller is the auth response thread).
        notifier.notifyIfFirstLogin(user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null)

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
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
            reason = any(),
            audience = anyOrNull(),
            master = any(),
        )
    }

    // ── PR-37 §9.5 — unfamiliar-geo variant ─────────────────────────────

    @Test
    fun `unfamiliar geo on familiar device — sends UNFAMILIAR_LOCATION variant + records new geo + no markNewDeviceLogin`() {
        // count >= 2 (familiar device), geo is NOT in last-7 cluster.
        // Should fire UNFAMILIAR_LOCATION email, RECORD the new geo, but
        // NOT mark the device-change signal (that's specifically for the
        // first-device entry-point per PR-36).
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(3L)
        // A row that predates this sign-in = the device is already known. This, not
        // the count, is what survives session continuation on re-login.
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)
        whenever(suspiciousActivitySignals.recentSignInGeos(eq(user.id!!)))
            .thenReturn(setOf(524901L, 498817L)) // Moscow, St. Petersburg

        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "203.0.113.5",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 13.0) Gecko/20100101 Firefox/121.0",
            geonameHeader = 472045L, // Voronezh — not in cluster
        )

        verify(lifecycleEmailService).sendNewDeviceLogin(
            to = eq("alice@example.com"),
            locale = any(),
            deviceLabel = eq("Mac · Firefox"),
            locationLabel = any(),
            signInAt = eq(now),
            recoveryUrl = eq("https://qleex.com/profile/security"),
            reason = eq(SignInAlertReason.UNFAMILIAR_LOCATION),
            audience = anyOrNull(),
            master = any(),
        )
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "sent_unfamiliar_geo").count())
        // Cluster updated with the new geo so next login from Voronezh is familiar.
        verify(suspiciousActivitySignals).recordSignInGeo(eq(user.id!!), eq(472045L))
        // NEW_DEVICE-specific marker MUST NOT fire — unfamiliar-geo is
        // a separate signature from the credential-takeover entry-point.
        verify(suspiciousActivitySignals, never()).markNewDeviceLogin(any())
    }

    @Test
    fun `familiar geo on familiar device — silent, but cluster still updated`() {
        // count >= 2, geo IS in last-7 cluster → no email, no first-device
        // mark. The cluster is still touched so the score (epoch-ms) refreshes
        // for the matching entry — keeps the oldest-eviction order honest.
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(3L)
        // A row that predates this sign-in = the device is already known. This, not
        // the count, is what survives session continuation on re-login.
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)
        whenever(suspiciousActivitySignals.recentSignInGeos(eq(user.id!!)))
            .thenReturn(setOf(524901L, 498817L))

        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "1.2.3.4",
            userAgent = "ua",
            geonameHeader = 524901L, // Moscow — familiar
        )

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals(1.0, meterRegistry.counter("auth.new_device_login.notifier", "outcome", "skipped_recurring_device").count())
        verify(suspiciousActivitySignals).recordSignInGeo(eq(user.id!!), eq(524901L))
        verify(suspiciousActivitySignals, never()).markNewDeviceLogin(any())
    }

    @Test
    fun `unfamiliar geo but empty cluster — silent (first observation, can't be unfamiliar)`() {
        // A brand-new or long-inactive user has an empty cluster. The
        // detector can't fire UNFAMILIAR_LOCATION on the first observation
        // (nothing to compare against). Only count == 1 (first-device)
        // would alert here — the test simulates count >= 2 to isolate the
        // unfamiliar-geo path.
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(3L)
        // A row that predates this sign-in = the device is already known. This, not
        // the count, is what survives session continuation on re-login.
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)
        whenever(suspiciousActivitySignals.recentSignInGeos(eq(user.id!!))).thenReturn(emptySet())

        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "1.2.3.4",
            userAgent = "ua",
            geonameHeader = 524901L,
        )

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        // Still record the geo so the cluster seeds — next visit can be evaluated.
        verify(suspiciousActivitySignals).recordSignInGeo(eq(user.id!!), eq(524901L))
    }

    @Test
    fun `first device + new geo — sends NEW_DEVICE (not UNFAMILIAR), marks device-change, records geo`() {
        // count == 1 takes precedence over the geo check — first-time-on-
        // this-device is the stronger signal for the credential-takeover
        // chain (PR-36 detector keys off this). Same email template, just
        // the canonical NEW_DEVICE copy.
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(1L)
        whenever(suspiciousActivitySignals.recentSignInGeos(eq(user.id!!)))
            .thenReturn(setOf(498817L)) // some other city

        notifier.notifyIfFirstLogin(
            user = user,
            deviceId = "dev-1",
            clientIp = "1.2.3.4",
            userAgent = "ua",
            geonameHeader = 524901L, // technically also unfamiliar — but NEW_DEVICE wins
        )

        verify(lifecycleEmailService).sendNewDeviceLogin(
            to = any(),
            locale = any(),
            deviceLabel = any(),
            locationLabel = any(),
            signInAt = any(),
            recoveryUrl = any(),
            reason = eq(SignInAlertReason.NEW_DEVICE),
            audience = anyOrNull(),
            master = any(),
        )
        verify(suspiciousActivitySignals).markNewDeviceLogin(eq(user.id!!))
        verify(suspiciousActivitySignals).recordSignInGeo(eq(user.id!!), eq(524901L))
    }

    @Test
    fun `no geo header — cluster never touched, no unfamiliar-geo trigger`() {
        // No nginx geoname → can't evaluate or update cluster. The
        // first-device path still works on its own. Mobile clients hitting
        // the API directly bypass the nginx GeoIP module.
        whenever(refreshTokenRepository.countByUserIdAndDeviceId(eq(user.id!!), eq("dev-1"))).thenReturn(3L)
        // A row that predates this sign-in = the device is already known. This, not
        // the count, is what survives session continuation on re-login.
        whenever(refreshTokenRepository.existsDeviceRowCreatedBefore(eq(user.id!!), eq("dev-1"), any()))
            .thenReturn(true)

        notifier.notifyIfFirstLogin(
            user = user, deviceId = "dev-1", clientIp = "1.2.3.4", userAgent = "ua", geonameHeader = null,
        )

        verify(lifecycleEmailService, never()).sendNewDeviceLogin(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        verify(suspiciousActivitySignals, never()).recentSignInGeos(any())
        verify(suspiciousActivitySignals, never()).recordSignInGeo(any(), any())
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
