package com.qleex.notifications.push

import com.qleex.notifications.push.dto.PushKeysDto
import com.qleex.notifications.push.dto.RegisterPushEndpointDto
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.EndpointStatus
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.repository.PushEndpointRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PushEndpointServiceTest {

    @Mock
    lateinit var repository: PushEndpointRepository

    private lateinit var service: PushEndpointService

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    private val properties = WebPushProperties(
        enabled = true,
        web = WebPushProperties.WebConfig(enabled = true),
        maxEndpointsPerUser = 3,
        staleDays = 90,
        maxFailureCount = 5,
    )

    @BeforeEach
    fun setUp() {
        service = PushEndpointService(repository, properties)
    }

    @Test
    fun `subscribe creates new endpoint`() {
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.WEB, "https://push.example.com/sub1"))
            .thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            val ep = it.arguments[0] as PushEndpoint
            PushEndpoint(
                user = ep.user,
                platform = ep.platform,
                provider = ep.provider,
                endpoint = ep.endpoint,
                p256dh = ep.p256dh,
                authSecret = ep.authSecret,
                userAgent = ep.userAgent,
                status = ep.status,
                lastSeenAt = ep.lastSeenAt,
            ).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val dto = RegisterPushEndpointDto(
            endpoint = "https://push.example.com/sub1",
            keys = PushKeysDto(p256dh = "key1", auth = "auth1"),
        )
        val result = service.subscribe(user, dto, "Mozilla/5.0")

        assertEquals("WEB", result.platform)
        assertEquals("ACTIVE", result.status)
        verify(repository).save(argThat<PushEndpoint> {
            endpoint == "https://push.example.com/sub1" && p256dh == "key1" && authSecret == "auth1"
        })
    }

    @Test
    fun `subscribe is idempotent - updates existing endpoint`() {
        val existingId = UUID.randomUUID()
        val existing = PushEndpoint(
            user = user,
            platform = PushPlatform.WEB,
            provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/sub1",
            p256dh = "old_key",
            authSecret = "old_auth",
            userAgent = "old_ua",
            failureCount = 3,
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, existingId)
        }

        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.WEB, "https://push.example.com/sub1"))
            .thenReturn(existing)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer { it.arguments[0] }

        val dto = RegisterPushEndpointDto(
            endpoint = "https://push.example.com/sub1",
            keys = PushKeysDto(p256dh = "new_key", auth = "new_auth"),
        )
        val result = service.subscribe(user, dto, "NewUA")

        assertEquals(existingId, result.id)
        verify(repository).save(argThat<PushEndpoint> {
            p256dh == "new_key" && authSecret == "new_auth" && userAgent == "NewUA" && failureCount == 0
        })
    }

    @Test
    fun `subscribe evicts oldest failed when max exceeded`() {
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.WEB, "https://push.example.com/new"))
            .thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(3) // at max

        val failedEp = PushEndpoint(
            user = user, platform = PushPlatform.WEB, provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/old",
            status = EndpointStatus.FAILED,
            lastSeenAt = Instant.now().minus(60, ChronoUnit.DAYS),
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        val activeEp = PushEndpoint(
            user = user, platform = PushPlatform.WEB, provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/active",
            status = EndpointStatus.ACTIVE,
            lastSeenAt = Instant.now(),
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }

        whenever(repository.findAllByUserId(userId)).thenReturn(listOf(failedEp, activeEp, activeEp))
        whenever(repository.saveAll(any<List<PushEndpoint>>())).thenReturn(emptyList())
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            val ep = it.arguments[0] as PushEndpoint
            ep.apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val dto = RegisterPushEndpointDto(
            endpoint = "https://push.example.com/new",
            keys = PushKeysDto(p256dh = "k", auth = "a"),
        )
        service.subscribe(user, dto, null)

        verify(repository).saveAll(
            argThat<List<PushEndpoint>> {
                // Exactly the one oldest FAILED endpoint is evicted (not an ACTIVE one).
                size == 1 && first().endpoint == "https://push.example.com/old" &&
                    first().status == EndpointStatus.EXPIRED
            },
        )
    }

    @Test
    fun `unsubscribe marks REVOKED - idempotent`() {
        val ep = PushEndpoint(
            user = user, platform = PushPlatform.WEB, provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/sub1",
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.WEB, "https://push.example.com/sub1"))
            .thenReturn(ep)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer { it.arguments[0] }

        service.unsubscribe(user, "https://push.example.com/sub1")
        assertEquals(EndpointStatus.REVOKED, ep.status)

        // Second call — already REVOKED, should not save again
        reset(repository)
        ep.status = EndpointStatus.REVOKED
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.WEB, "https://push.example.com/sub1"))
            .thenReturn(ep)
        service.unsubscribe(user, "https://push.example.com/sub1")
        verify(repository, never()).save(any())
    }

    @Test
    fun `subscribe rejects non-HTTPS endpoint`() {
        val dto = RegisterPushEndpointDto(
            endpoint = "http://push.example.com/sub1",
            keys = PushKeysDto(p256dh = "k", auth = "a"),
        )
        assertThrows<IllegalArgumentException> {
            service.subscribe(user, dto, null)
        }
    }

    @Test
    fun `subscribe creates iOS APNS endpoint with device token and no keys`() {
        val token = "a1b2c3d4e5f6abcdef0123456789"
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.IOS, token)).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            (it.arguments[0] as PushEndpoint).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val dto = RegisterPushEndpointDto(
            endpoint = token,
            platform = PushPlatform.IOS,
            provider = PushProvider.APNS,
            deviceLabel = "iPhone 15",
        )
        val result = service.subscribe(user, dto, "QleexiOS/1.0")

        assertEquals("IOS", result.platform)
        assertEquals("ACTIVE", result.status)
        verify(repository).save(
            argThat<PushEndpoint> {
                platform == PushPlatform.IOS && provider == PushProvider.APNS &&
                    endpoint == token && p256dh == null && authSecret == null
            },
        )
    }

    @Test
    fun `subscribe creates Android RUSTORE endpoint`() {
        val token = "rustore-token-xyz"
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.ANDROID, token)).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            (it.arguments[0] as PushEndpoint).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val dto = RegisterPushEndpointDto(
            endpoint = token,
            platform = PushPlatform.ANDROID,
            provider = PushProvider.RUSTORE,
        )
        val result = service.subscribe(user, dto, "QleexAndroid/1.0")

        assertEquals("ANDROID", result.platform)
        verify(repository).save(
            argThat<PushEndpoint> {
                platform == PushPlatform.ANDROID && provider == PushProvider.RUSTORE &&
                    endpoint == token && p256dh == null && authSecret == null
            },
        )
    }

    @Test
    fun `subscribe accepts Android FCM and HMS providers`() {
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.findByUserIdAndPlatformAndEndpoint(eq(userId), eq(PushPlatform.ANDROID), any()))
            .thenReturn(null)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            (it.arguments[0] as PushEndpoint).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        service.subscribe(
            user,
            RegisterPushEndpointDto(endpoint = "fcm-tok", platform = PushPlatform.ANDROID, provider = PushProvider.FCM),
            null,
        )
        service.subscribe(
            user,
            RegisterPushEndpointDto(endpoint = "hms-tok", platform = PushPlatform.ANDROID, provider = PushProvider.HMS),
            null,
        )

        verify(repository).save(argThat<PushEndpoint> { provider == PushProvider.FCM })
        verify(repository).save(argThat<PushEndpoint> { provider == PushProvider.HMS })
    }

    @Test
    fun `subscribe rejects Android endpoint without an explicit provider`() {
        val dto = RegisterPushEndpointDto(endpoint = "tok", platform = PushPlatform.ANDROID, provider = null)
        assertThrows<IllegalArgumentException> { service.subscribe(user, dto, null) }
    }

    @Test
    fun `subscribe rejects native endpoint carrying Web Push keys`() {
        val dto = RegisterPushEndpointDto(
            endpoint = "tok",
            platform = PushPlatform.IOS,
            provider = PushProvider.APNS,
            keys = PushKeysDto(p256dh = "k", auth = "a"),
        )
        assertThrows<IllegalArgumentException> { service.subscribe(user, dto, null) }
    }

    @Test
    fun `subscribe rejects provider that does not match platform`() {
        val dto = RegisterPushEndpointDto(endpoint = "tok", platform = PushPlatform.IOS, provider = PushProvider.FCM)
        assertThrows<IllegalArgumentException> { service.subscribe(user, dto, null) }
    }

    @Test
    fun `unsubscribe revokes native endpoint by platform`() {
        val token = "apns-token-1"
        val ep = PushEndpoint(
            user = user, platform = PushPlatform.IOS, provider = PushProvider.APNS, endpoint = token,
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.IOS, token)).thenReturn(ep)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer { it.arguments[0] }

        service.unsubscribe(user, token, PushPlatform.IOS)

        assertEquals(EndpointStatus.REVOKED, ep.status)
    }

    @Test
    fun `markFailure marks EXPIRED when permanent`() {
        val epId = UUID.randomUUID()
        val ep = PushEndpoint(
            user = user, platform = PushPlatform.WEB, provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/sub1",
            failureCount = 0,
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, epId)
        }
        whenever(repository.findById(epId)).thenReturn(Optional.of(ep))
        whenever(repository.save(any<PushEndpoint>())).thenAnswer { it.arguments[0] }

        service.markFailure(epId, permanent = true)

        assertEquals(EndpointStatus.EXPIRED, ep.status)
        assertEquals(1, ep.failureCount)
    }

    @Test
    fun `pruneStaleEndpoints marks unseen endpoints as EXPIRED`() {
        val staleEp = PushEndpoint(
            user = user, platform = PushPlatform.WEB, provider = PushProvider.WEB_PUSH,
            endpoint = "https://push.example.com/stale",
            lastSeenAt = Instant.now().minus(100, ChronoUnit.DAYS),
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        whenever(repository.findStaleEndpoints(any(), eq(5))).thenReturn(listOf(staleEp))
        whenever(repository.saveAll(any<List<PushEndpoint>>())).thenReturn(emptyList())

        service.pruneStaleEndpoints()

        assertEquals(EndpointStatus.EXPIRED, staleEp.status)
        verify(repository).saveAll(any<List<PushEndpoint>>())
    }

    @Test
    fun `hasActiveEndpoints delegates to repository`() {
        whenever(repository.existsByUserIdAndStatus(userId, EndpointStatus.ACTIVE)).thenReturn(true)
        assertTrue(service.hasActiveEndpoints(userId))

        whenever(repository.existsByUserIdAndStatus(userId, EndpointStatus.ACTIVE)).thenReturn(false)
        assertFalse(service.hasActiveEndpoints(userId))
    }

    @Test
    fun `subscribe rejects WEB endpoint with null keys`() {
        val dto = RegisterPushEndpointDto(endpoint = "https://push.example.com/sub1", keys = null)
        assertThrows<IllegalArgumentException> { service.subscribe(user, dto, null) }
    }

    @Test
    fun `subscribe infers APNS provider for iOS when provider omitted`() {
        val token = "abcdef0123456789abcdef01"
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.IOS, token)).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            (it.arguments[0] as PushEndpoint).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val dto = RegisterPushEndpointDto(endpoint = token, platform = PushPlatform.IOS, provider = null)
        val result = service.subscribe(user, dto, null)

        assertEquals("IOS", result.platform)
        verify(repository).save(argThat<PushEndpoint> { provider == PushProvider.APNS })
    }

    @Test
    fun `subscribe rejects ANDROID with WEB_PUSH or APNS provider`() {
        assertThrows<IllegalArgumentException> {
            service.subscribe(
                user,
                RegisterPushEndpointDto(endpoint = "t", platform = PushPlatform.ANDROID, provider = PushProvider.WEB_PUSH),
                null,
            )
        }
        assertThrows<IllegalArgumentException> {
            service.subscribe(
                user,
                RegisterPushEndpointDto(endpoint = "t", platform = PushPlatform.ANDROID, provider = PushProvider.APNS),
                null,
            )
        }
    }

    @Test
    fun `subscribe re-registration updates provider and preserves null keys for native`() {
        val token = "android-token-migrate"
        val existing = PushEndpoint(
            user = user,
            platform = PushPlatform.ANDROID,
            provider = PushProvider.FCM,
            endpoint = token,
            p256dh = null,
            authSecret = null,
            deviceLabel = "Pixel",
            userAgent = "old-ua",
        ).apply {
            val f = PushEndpoint::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, UUID.randomUUID())
        }
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.ANDROID, token)).thenReturn(existing)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer { it.arguments[0] }

        // Same token slot re-registered via RuStore after the device dropped GMS.
        val dto = RegisterPushEndpointDto(endpoint = token, platform = PushPlatform.ANDROID, provider = PushProvider.RUSTORE)
        service.subscribe(user, dto, "new-ua")

        verify(repository).save(
            argThat<PushEndpoint> {
                provider == PushProvider.RUSTORE && p256dh == null && authSecret == null && userAgent == "new-ua"
            },
        )
    }

    @Test
    fun `subscribe truncates an over-long user agent to the storage cap`() {
        val token = "0a1b2c3d4e5f60a1b2c3d4e5f6"
        whenever(repository.findByUserIdAndPlatformAndEndpoint(userId, PushPlatform.IOS, token)).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0)
        whenever(repository.save(any<PushEndpoint>())).thenAnswer {
            (it.arguments[0] as PushEndpoint).apply {
                val f = PushEndpoint::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(this, UUID.randomUUID())
            }
        }

        val longUa = "U".repeat(1000)
        val dto = RegisterPushEndpointDto(endpoint = token, platform = PushPlatform.IOS, provider = PushProvider.APNS)
        service.subscribe(user, dto, longUa)

        verify(repository).save(argThat<PushEndpoint> { (userAgent?.length ?: 0) == 512 })
    }
}
