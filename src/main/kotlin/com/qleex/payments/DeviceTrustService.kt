package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.payments.dto.TrustedDeviceDto
import com.qleex.payments.entity.TrustedDevice
import com.qleex.payments.enums.DevicePlatform
import com.qleex.payments.enums.DeviceRevokedReason
import com.qleex.payments.enums.DeviceTrustStatus
import com.qleex.payments.repository.TrustedDeviceRepository
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class DeviceTrustService(
    private val trustedDeviceRepository: TrustedDeviceRepository,
    private val deviceTrustProperties: DeviceTrustProperties,
    private val auditService: AuditService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val objectMapper = JsonMapper.builder().build()

    @Transactional
    fun resolveOrCreateDevice(
        user: User,
        deviceId: String,
        platform: DevicePlatform = DevicePlatform.WEB,
        ip: String? = null,
        ua: String? = null,
    ): TrustedDevice {
        val existing = trustedDeviceRepository.findByUserIdAndDeviceId(user.id!!, deviceId)
        if (existing != null) {
            existing.lastSeenAt = Instant.now(clock)
            existing.updatedAt = Instant.now(clock)
            if (ip != null) existing.lastIpHash = sha256(ip)
            if (ua != null) existing.lastUaHash = sha256(ua)
            return trustedDeviceRepository.save(existing)
        }

        val device = TrustedDevice(
            user = user,
            deviceId = deviceId,
            platform = platform,
            lastIpHash = ip?.let { sha256(it) },
            lastUaHash = ua?.let { sha256(it) },
            fingerprintHash = computeFingerprint(deviceId, ua),
        )
        return trustedDeviceRepository.save(device)
    }

    fun isTrustedForSavedPayments(userId: UUID, deviceId: String, currentIp: String? = null, currentUa: String? = null): Boolean {
        val device = trustedDeviceRepository.findByUserIdAndDeviceId(userId, deviceId) ?: return false
        if (device.trustStatus != DeviceTrustStatus.TRUSTED) return false
        val expiresAt = device.trustExpiresAt
        if (expiresAt != null && expiresAt.isBefore(Instant.now(clock))) return false
        if (evaluateRiskSignals(device, currentIp, currentUa)) return false
        return true
    }

    fun evaluateRiskSignals(device: TrustedDevice, currentIp: String? = null, currentUa: String? = null): Boolean {
        var riskIncrease = 0

        if (currentIp != null && device.lastIpHash != null && sha256(currentIp) != device.lastIpHash) {
            riskIncrease += 20
        }
        if (currentUa != null && device.lastUaHash != null && sha256(currentUa) != device.lastUaHash) {
            riskIncrease += 15
        }

        val newFingerprint = computeFingerprint(device.deviceId, currentUa)
        if (newFingerprint != null && device.fingerprintHash != null && newFingerprint != device.fingerprintHash) {
            log.warn("Fingerprint drift detected for device {} of user {}", device.deviceId, device.user.id)
            revokeDevice(device, DeviceRevokedReason.FINGERPRINT_DRIFT)
            return true
        }

        if (riskIncrease > 0) {
            device.riskScore += riskIncrease
            device.updatedAt = Instant.now(clock)
            trustedDeviceRepository.save(device)
        }

        if (device.riskScore > 50) return true

        val inactivityThreshold = Instant.now(clock).minus(deviceTrustProperties.inactivityThresholdDays, ChronoUnit.DAYS)
        if (device.lastSeenAt.isBefore(inactivityThreshold)) return true

        return false
    }

    @Transactional
    fun markTrustedAfterReconfirmation(userId: UUID, deviceId: String): TrustedDevice {
        val device = trustedDeviceRepository.findByUserIdAndDeviceId(userId, deviceId)
            ?: throw BusinessRuleException("Устройство не найдено")

        val trustedCount = trustedDeviceRepository.countTrustedByUserId(userId)
        if (device.trustStatus != DeviceTrustStatus.TRUSTED && trustedCount >= deviceTrustProperties.maxTrustedDevicesPerUser) {
            throw BusinessRuleException("Достигнут лимит доверенных устройств (${deviceTrustProperties.maxTrustedDevicesPerUser})")
        }

        device.trustStatus = DeviceTrustStatus.TRUSTED
        device.trustedAt = Instant.now(clock)
        device.trustExpiresAt = Instant.now(clock).plus(deviceTrustProperties.trustDurationDays, ChronoUnit.DAYS)
        device.riskScore = 0
        device.consecutiveFailures = 0
        device.updatedAt = Instant.now(clock)
        val saved = trustedDeviceRepository.save(device)

        auditService.log(
            action = "TRUSTED_DEVICE_ADDED",
            actorId = userId,
            entityType = "TRUSTED_DEVICE",
            entityId = device.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("deviceId" to deviceId)),
        )

        return saved
    }

    @Transactional
    fun renewTrust(userId: UUID, deviceId: String) {
        val device = trustedDeviceRepository.findByUserIdAndDeviceId(userId, deviceId) ?: return
        if (device.trustStatus != DeviceTrustStatus.TRUSTED) return
        device.trustExpiresAt = Instant.now(clock).plus(deviceTrustProperties.trustDurationDays, ChronoUnit.DAYS)
        device.riskScore = 0
        device.consecutiveFailures = 0
        device.lastSeenAt = Instant.now(clock)
        device.updatedAt = Instant.now(clock)
        trustedDeviceRepository.save(device)
    }

    @Transactional
    fun revokeDevice(userId: UUID, deviceId: String, reason: DeviceRevokedReason) {
        val device = trustedDeviceRepository.findByUserIdAndDeviceId(userId, deviceId) ?: return
        revokeDevice(device, reason)
    }

    @Transactional
    fun revokeDevice(device: TrustedDevice, reason: DeviceRevokedReason) {
        if (device.trustStatus == DeviceTrustStatus.REVOKED) return
        device.trustStatus = DeviceTrustStatus.REVOKED
        device.revokedReason = reason
        device.updatedAt = Instant.now(clock)
        trustedDeviceRepository.save(device)

        auditService.log(
            action = "TRUSTED_DEVICE_REVOKED",
            actorId = device.user.id,
            entityType = "TRUSTED_DEVICE",
            entityId = device.id.toString(),
            metadata = """{"deviceId":"${device.deviceId}","reason":"$reason"}""",
        )

        log.info("Device {} of user {} revoked: {}", device.deviceId, device.user.id, reason)
    }

    @Transactional
    fun incrementFailure(userId: UUID, deviceId: String) {
        val device = trustedDeviceRepository.findByUserIdAndDeviceId(userId, deviceId) ?: return
        device.consecutiveFailures++
        device.updatedAt = Instant.now(clock)
        if (device.consecutiveFailures >= deviceTrustProperties.maxConsecutiveFailures) {
            revokeDevice(device, DeviceRevokedReason.CONSECUTIVE_FAILURES)
        } else {
            trustedDeviceRepository.save(device)
        }
    }

    fun getDevicesForUser(userId: UUID): List<TrustedDeviceDto> =
        trustedDeviceRepository.findByUserId(userId)
            .filter { it.trustStatus != DeviceTrustStatus.REVOKED }
            .map { TrustedDeviceDto.from(it) }

    @Transactional
    fun revokeAllForAccountDeletion(userId: UUID) {
        trustedDeviceRepository.findTrustedByUserId(userId).forEach { device ->
            revokeDevice(device, DeviceRevokedReason.ACCOUNT_DELETION)
        }
    }

    @Transactional
    fun expireDevices() {
        val now = Instant.now(clock)
        trustedDeviceRepository.findExpiredTrustedDevices(now).forEach { device ->
            revokeDevice(device, DeviceRevokedReason.EXPIRED)
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun computeFingerprint(deviceId: String, ua: String?): String? {
        if (ua == null) return null
        return sha256("$deviceId:$ua")
    }
}
