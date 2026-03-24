package com.qleex.consent.entity

import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "consent_preferences")
class ConsentPreferences(
    @Column(name = "device_id", nullable = false)
    val deviceId: String,

    @Column(name = "user_id")
    var userId: UUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var functional: ConsentDecision = ConsentDecision.UNDECIDED,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var analytics: ConsentDecision = ConsentDecision.UNDECIDED,

    @Enumerated(EnumType.STRING)
    @Column(name = "analytics_mode", nullable = false)
    var analyticsMode: AnalyticsConsentMode = AnalyticsConsentMode.OFF,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var marketing: ConsentDecision = ConsentDecision.UNDECIDED,

    @Column(name = "consent_version", nullable = false)
    var consentVersion: Int = 0,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
