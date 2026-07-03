package com.qleex.notifications.push.entity

import com.qleex.notifications.push.enums.EndpointStatus
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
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
@Table(name = "push_endpoints")
class PushEndpoint(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val platform: PushPlatform,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var provider: PushProvider,

    @Column(nullable = false)
    var endpoint: String,

    @Column(name = "p256dh")
    var p256dh: String? = null,

    @Column(name = "auth_secret")
    var authSecret: String? = null,

    @Column(name = "user_agent")
    var userAgent: String? = null,

    @Column(name = "device_label")
    var deviceLabel: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: EndpointStatus = EndpointStatus.ACTIVE,

    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,

    @Column(name = "last_success_at")
    var lastSuccessAt: Instant? = null,

    @Column(name = "last_failure_at")
    var lastFailureAt: Instant? = null,

    @Column(name = "failure_count", nullable = false)
    var failureCount: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
