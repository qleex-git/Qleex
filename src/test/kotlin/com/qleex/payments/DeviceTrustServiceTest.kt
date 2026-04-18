package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.payments.entity.TrustedDevice
import com.qleex.payments.enums.DevicePlatform
import com.qleex.payments.enums.DeviceRevokedReason
import com.qleex.payments.enums.DeviceTrustStatus
import com.qleex.payments.repository.TrustedDeviceRepository
import com.qleex.testUser
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class DeviceTrustServiceTest {

    @Mock
    lateinit var trustedDeviceRepository: TrustedDeviceRepository

    @Mock
    lateinit var auditService: AuditService

    private val properties = DeviceTrustProperties()

    private lateinit var service: DeviceTrustService

    @BeforeEach
    fun setUp() {
        service = DeviceTrustService(trustedDeviceRepository, properties, auditService, java.time.Clock.systemUTC())
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    // --- resolveOrCreateDevice ---

    @Test
    fun `resolveOrCreateDevice creates new device when not found`() {
        val user = testUser()
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(user.id!!, "dev-1")).thenReturn(null)
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.resolveOrCreateDevice(user, "dev-1", DevicePlatform.ANDROID, "1.2.3.4", "Chrome/100")

        assertThat(result.deviceId).isEqualTo("dev-1")
        assertThat(result.platform).isEqualTo(DevicePlatform.ANDROID)
        assertThat(result.trustStatus).isEqualTo(DeviceTrustStatus.PENDING)
        assertThat(result.lastIpHash).isEqualTo(sha256("1.2.3.4"))
        assertThat(result.lastUaHash).isEqualTo(sha256("Chrome/100"))
        assertThat(result.fingerprintHash).isEqualTo(sha256("dev-1:Chrome/100"))
        verify(trustedDeviceRepository).save(any<TrustedDevice>())
    }

    @Test
    fun `resolveOrCreateDevice updates existing device lastSeenAt`() {
        val user = testUser()
        val oldSeenAt = Instant.now().minus(1, ChronoUnit.DAYS)
        val existing = TrustedDevice(user = user, deviceId = "dev-1").apply { lastSeenAt = oldSeenAt }
        setId(existing, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(user.id!!, "dev-1")).thenReturn(existing)
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.resolveOrCreateDevice(user, "dev-1")

        assertThat(result.lastSeenAt).isAfter(oldSeenAt)
        verify(trustedDeviceRepository).save(existing)
    }

    @Test
    fun `resolveOrCreateDevice updates IP and UA hashes on existing device`() {
        val user = testUser()
        val existing = TrustedDevice(user = user, deviceId = "dev-1", lastIpHash = sha256("old-ip"), lastUaHash = sha256("old-ua"))
        setId(existing, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(user.id!!, "dev-1")).thenReturn(existing)
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.resolveOrCreateDevice(user, "dev-1", ip = "new-ip", ua = "new-ua")

        assertThat(result.lastIpHash).isEqualTo(sha256("new-ip"))
        assertThat(result.lastUaHash).isEqualTo(sha256("new-ua"))
    }

    // --- isTrustedForSavedPayments ---

    @Test
    fun `isTrustedForSavedPayments returns true for TRUSTED device`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.TRUSTED,
            lastSeenAt = Instant.now(),
        ).apply {
            trustExpiresAt = Instant.now().plus(30, ChronoUnit.DAYS)
        }
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)

        val result = service.isTrustedForSavedPayments(userId, "dev-1")

        assertThat(result).isTrue()
    }

    @Test
    fun `isTrustedForSavedPayments returns false for PENDING device`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.PENDING,
        )
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)

        val result = service.isTrustedForSavedPayments(userId, "dev-1")

        assertThat(result).isFalse()
    }

    @Test
    fun `isTrustedForSavedPayments returns false when device not found`() {
        val userId = UUID.randomUUID()
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(null)

        val result = service.isTrustedForSavedPayments(userId, "dev-1")

        assertThat(result).isFalse()
    }

    @Test
    fun `isTrustedForSavedPayments returns false when trust expired`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.TRUSTED,
            lastSeenAt = Instant.now(),
        ).apply {
            trustExpiresAt = Instant.now().minus(1, ChronoUnit.DAYS)
        }
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)

        val result = service.isTrustedForSavedPayments(userId, "dev-1")

        assertThat(result).isFalse()
    }

    // --- evaluateRiskSignals ---

    @Test
    fun `evaluateRiskSignals detects IP change and increments risk score`() {
        val user = testUser()
        val device = TrustedDevice(
            user = user,
            deviceId = "dev-1",
            lastIpHash = sha256("old-ip"),
            lastUaHash = sha256("same-ua"),
            fingerprintHash = sha256("dev-1:same-ua"),
            lastSeenAt = Instant.now(),
        )
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        service.evaluateRiskSignals(device, "new-ip", "same-ua")

        assertThat(device.riskScore).isEqualTo(20)
        verify(trustedDeviceRepository).save(device)
    }

    @Test
    fun `evaluateRiskSignals detects UA change and increments risk score`() {
        val user = testUser()
        val device = TrustedDevice(
            user = user,
            deviceId = "dev-1",
            lastIpHash = sha256("same-ip"),
            lastUaHash = sha256("old-ua"),
            fingerprintHash = null,
            lastSeenAt = Instant.now(),
        )
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        service.evaluateRiskSignals(device, "same-ip", "new-ua")

        assertThat(device.riskScore).isEqualTo(15)
        verify(trustedDeviceRepository).save(device)
    }

    @Test
    fun `evaluateRiskSignals detects fingerprint drift and revokes device`() {
        val user = testUser()
        val device = TrustedDevice(
            user = user,
            deviceId = "dev-1",
            lastIpHash = sha256("same-ip"),
            lastUaHash = sha256("old-ua"),
            fingerprintHash = sha256("dev-1:old-ua"),
            trustStatus = DeviceTrustStatus.TRUSTED,
            lastSeenAt = Instant.now(),
        )
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.evaluateRiskSignals(device, "same-ip", "new-ua")

        assertThat(result).isTrue()
        assertThat(device.trustStatus).isEqualTo(DeviceTrustStatus.REVOKED)
        assertThat(device.revokedReason).isEqualTo(DeviceRevokedReason.FINGERPRINT_DRIFT)
    }

    @Test
    fun `evaluateRiskSignals returns true when riskScore exceeds 50`() {
        val user = testUser()
        val device = TrustedDevice(
            user = user,
            deviceId = "dev-1",
            lastIpHash = sha256("old-ip"),
            lastUaHash = sha256("same-ua"),
            fingerprintHash = sha256("dev-1:same-ua"),
            lastSeenAt = Instant.now(),
        ).apply { riskScore = 40 }
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.evaluateRiskSignals(device, "new-ip", "same-ua")

        assertThat(result).isTrue()
        assertThat(device.riskScore).isEqualTo(60)
    }

    @Test
    fun `evaluateRiskSignals returns true when device inactive too long`() {
        val user = testUser()
        val device = TrustedDevice(
            user = user,
            deviceId = "dev-1",
            lastSeenAt = Instant.now().minus(100, ChronoUnit.DAYS),
        )
        setId(device, UUID.randomUUID())

        val result = service.evaluateRiskSignals(device)

        assertThat(result).isTrue()
    }

    // --- markTrustedAfterReconfirmation ---

    @Test
    fun `markTrustedAfterReconfirmation sets device to TRUSTED with expiry`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.PENDING,
        ).apply { riskScore = 30; consecutiveFailures = 2 }
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)
        whenever(trustedDeviceRepository.countTrustedByUserId(userId)).thenReturn(0)
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        val result = service.markTrustedAfterReconfirmation(userId, "dev-1")

        assertThat(result.trustStatus).isEqualTo(DeviceTrustStatus.TRUSTED)
        assertThat(result.trustedAt).isNotNull()
        assertThat(result.trustExpiresAt).isNotNull()
        assertThat(result.trustExpiresAt).isAfter(Instant.now().plus(89, ChronoUnit.DAYS))
        assertThat(result.riskScore).isEqualTo(0)
        assertThat(result.consecutiveFailures).isEqualTo(0)
        verify(auditService).log(
            action = any(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `markTrustedAfterReconfirmation throws when max devices reached`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.PENDING,
        )
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)
        whenever(trustedDeviceRepository.countTrustedByUserId(userId)).thenReturn(5)

        assertThatThrownBy {
            service.markTrustedAfterReconfirmation(userId, "dev-1")
        }.isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("Достигнут лимит доверенных устройств")
    }

    // --- incrementFailure ---

    @Test
    fun `incrementFailure revokes device after max consecutive failures`() {
        val userId = UUID.randomUUID()
        val device = TrustedDevice(
            user = testUser(id = userId),
            deviceId = "dev-1",
            trustStatus = DeviceTrustStatus.TRUSTED,
        ).apply { consecutiveFailures = 2 }
        setId(device, UUID.randomUUID())
        whenever(trustedDeviceRepository.findByUserIdAndDeviceId(userId, "dev-1")).thenReturn(device)
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        service.incrementFailure(userId, "dev-1")

        assertThat(device.consecutiveFailures).isEqualTo(3)
        assertThat(device.trustStatus).isEqualTo(DeviceTrustStatus.REVOKED)
        assertThat(device.revokedReason).isEqualTo(DeviceRevokedReason.CONSECUTIVE_FAILURES)
    }

    // --- revokeAllForAccountDeletion ---

    @Test
    fun `revokeAllForAccountDeletion revokes all trusted devices`() {
        val userId = UUID.randomUUID()
        val user = testUser(id = userId)
        val device1 = TrustedDevice(user = user, deviceId = "dev-1", trustStatus = DeviceTrustStatus.TRUSTED)
        val device2 = TrustedDevice(user = user, deviceId = "dev-2", trustStatus = DeviceTrustStatus.TRUSTED)
        setId(device1, UUID.randomUUID())
        setId(device2, UUID.randomUUID())
        whenever(trustedDeviceRepository.findTrustedByUserId(userId)).thenReturn(listOf(device1, device2))
        whenever(trustedDeviceRepository.save(any<TrustedDevice>())).thenAnswer { it.arguments[0] }

        service.revokeAllForAccountDeletion(userId)

        assertThat(device1.trustStatus).isEqualTo(DeviceTrustStatus.REVOKED)
        assertThat(device1.revokedReason).isEqualTo(DeviceRevokedReason.ACCOUNT_DELETION)
        assertThat(device2.trustStatus).isEqualTo(DeviceTrustStatus.REVOKED)
        assertThat(device2.revokedReason).isEqualTo(DeviceRevokedReason.ACCOUNT_DELETION)
        verify(trustedDeviceRepository, times(2)).save(any<TrustedDevice>())
    }
}
