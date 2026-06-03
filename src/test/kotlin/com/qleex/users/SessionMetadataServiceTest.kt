package com.qleex.users

import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class SessionMetadataServiceTest {

    private lateinit var refreshTokenRepository: RefreshTokenRepository
    private lateinit var clock: Clock
    private lateinit var svc: SessionMetadataService

    private val sid: UUID = UUID.randomUUID()
    private val now: Instant = Instant.parse("2026-05-25T12:00:00Z")

    @BeforeEach
    fun setup() {
        refreshTokenRepository = mock()
        clock = Clock.fixed(now, ZoneOffset.UTC)
        svc = SessionMetadataService(refreshTokenRepository, clock)
    }

    private fun rt(lastUsedAt: Instant?, ua: String? = null, ip: String? = null): RefreshToken =
        RefreshToken(
            user = testUser(),
            tokenHash = "h",
            deviceId = null,
            expiresAt = now.plusSeconds(3600),
            sessionId = sid,
            lastUsedAt = lastUsedAt,
            userAgentShort = ua,
            ipPrefix = ip,
            createdAt = Instant.now(),
        )

    @Test
    fun `first observation populates ua and ip-prefix`() {
        val row = rt(lastUsedAt = null)
        whenever(refreshTokenRepository.findBySessionId(any())).thenReturn(row)

        svc.recordRefresh(sid, "Mozilla/5.0 Test", "95.123.45.67")

        assertThat(row.lastUsedAt).isEqualTo(now)
        assertThat(row.userAgentShort).isEqualTo("Mozilla/5.0 Test")
        assertThat(row.ipPrefix).isEqualTo("95.123.45.0/24")
    }

    @Test
    fun `throttle window suppresses bumps within 5 minutes`() {
        val recent = now.minusSeconds(60)  // 1 min ago — inside throttle window
        val row = rt(lastUsedAt = recent, ua = "old-ua", ip = "1.2.3.0/24")
        whenever(refreshTokenRepository.findBySessionId(any())).thenReturn(row)

        svc.recordRefresh(sid, "new-ua", "9.9.9.9")

        assertThat(row.lastUsedAt).isEqualTo(recent)  // unchanged
        assertThat(row.userAgentShort).isEqualTo("old-ua")
        assertThat(row.ipPrefix).isEqualTo("1.2.3.0/24")
    }

    @Test
    fun `after throttle window lastUsedAt bumps but existing ua and ip are preserved`() {
        val stale = now.minusSeconds(10 * 60)  // 10 min ago — outside window
        val row = rt(lastUsedAt = stale, ua = "first-ua", ip = "1.2.3.0/24")
        whenever(refreshTokenRepository.findBySessionId(any())).thenReturn(row)

        svc.recordRefresh(sid, "new-ua", "9.9.9.9")

        assertThat(row.lastUsedAt).isEqualTo(now)
        // UA + IP NOT overwritten — first observation wins (carrier roaming etc.)
        assertThat(row.userAgentShort).isEqualTo("first-ua")
        assertThat(row.ipPrefix).isEqualTo("1.2.3.0/24")
    }

    @Test
    fun `unknown session is a no-op`() {
        whenever(refreshTokenRepository.findBySessionId(any())).thenReturn(null)
        // Must not throw.
        svc.recordRefresh(sid, "ua", "1.1.1.1")
    }

    @Test
    fun `ua is truncated to MAX_UA_LENGTH`() {
        val row = rt(lastUsedAt = null)
        whenever(refreshTokenRepository.findBySessionId(any())).thenReturn(row)
        val longUa = "x".repeat(500)

        svc.recordRefresh(sid, longUa, "10.0.0.1")

        assertThat(row.userAgentShort).hasSize(SessionMetadataService.MAX_UA_LENGTH)
    }
}

class IpPrefixTest {

    @Test
    fun `IPv4 truncated to slash-24`() {
        assertThat(IpPrefix.compute("95.123.45.67")).isEqualTo("95.123.45.0/24")
        assertThat(IpPrefix.compute("8.8.8.8")).isEqualTo("8.8.8.0/24")
    }

    @Test
    fun `IPv4 rejects out-of-range octets`() {
        assertThat(IpPrefix.compute("999.888.777.666")).isNull()
        assertThat(IpPrefix.compute("256.0.0.0")).isNull()
        assertThat(IpPrefix.compute("1.2.3.300")).isNull()
    }

    @Test
    fun `IPv6 uncompressed truncated to first 3 hextets`() {
        assertThat(IpPrefix.compute("2001:db8:abcd:ef01:0:0:0:1"))
            .isEqualTo("2001:db8:abcd::/48")
    }

    @Test
    fun `IPv6 compressed mid-address expands then truncates`() {
        assertThat(IpPrefix.compute("2001:db8:abcd:ef01::1"))
            .isEqualTo("2001:db8:abcd::/48")
        assertThat(IpPrefix.compute("2001:db8::1"))
            .isEqualTo("2001:db8:0::/48")
    }

    @Test
    fun `IPv6 leading-compressed (loopback and link-local) expands correctly`() {
        // ::1 → 0:0:0:0:0:0:0:1 → first 3 hextets all zero.
        assertThat(IpPrefix.compute("::1")).isEqualTo("0:0:0::/48")
        // fe80::1 → fe80:0:0:0:0:0:0:1 → first 3 = fe80:0:0
        assertThat(IpPrefix.compute("fe80::1")).isEqualTo("fe80:0:0::/48")
    }

    @Test
    fun `IPv6 with too many double-colons is rejected`() {
        assertThat(IpPrefix.compute("2001::db8::1")).isNull()
    }

    @Test
    fun `IPv6 with non-hex hextets is rejected`() {
        assertThat(IpPrefix.compute("zzzz:0:0:0:0:0:0:1")).isNull()
        assertThat(IpPrefix.compute("2001:gggg::1")).isNull()
    }

    @Test
    fun `garbage input returns null`() {
        assertThat(IpPrefix.compute("not-an-ip")).isNull()
        assertThat(IpPrefix.compute("")).isNull()
        assertThat(IpPrefix.compute("   ")).isNull()
        // Single colon, no hextet structure.
        assertThat(IpPrefix.compute(":")).isNull()
    }
}
