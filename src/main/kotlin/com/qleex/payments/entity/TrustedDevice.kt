package com.qleex.payments.entity

import com.qleex.payments.enums.DevicePlatform
import com.qleex.payments.enums.DeviceRevokedReason
import com.qleex.payments.enums.DeviceTrustStatus
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "trusted_devices")
class TrustedDevice(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "device_id", nullable = false)
    val deviceId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var platform: DevicePlatform = DevicePlatform.WEB,

    @Column(name = "device_name")
    var deviceName: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "trust_status", nullable = false)
    var trustStatus: DeviceTrustStatus = DeviceTrustStatus.PENDING,

    @Column(name = "trusted_at")
    var trustedAt: Instant? = null,

    @Column(name = "trust_expires_at")
    var trustExpiresAt: Instant? = null,

    @Column(name = "first_seen_at", nullable = false, updatable = false)
    val firstSeenAt: Instant = Instant.now(),

    @Column(name = "last_seen_at", nullable = false)
    var lastSeenAt: Instant = Instant.now(),

    @Column(name = "last_ip_hash")
    var lastIpHash: String? = null,

    @Column(name = "last_ua_hash")
    var lastUaHash: String? = null,

    @Column(name = "fingerprint_hash")
    var fingerprintHash: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "revoked_reason")
    var revokedReason: DeviceRevokedReason? = null,

    @Column(name = "attestation_provider")
    var attestationProvider: String? = null,

    @Column(name = "attestation_status")
    var attestationStatus: String? = null,

    @Column(name = "attested_at")
    var attestedAt: Instant? = null,

    @Column(name = "risk_score", nullable = false)
    var riskScore: Int = 0,

    @Column(name = "consecutive_failures", nullable = false)
    var consecutiveFailures: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
