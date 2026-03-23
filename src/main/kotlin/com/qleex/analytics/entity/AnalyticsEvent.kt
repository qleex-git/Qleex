package com.qleex.analytics.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "analytics_events")
class AnalyticsEvent(
    @Column(name = "event_name", nullable = false)
    val eventName: String,

    @Column(name = "user_id")
    val userId: UUID? = null,

    @Column(name = "session_id")
    val sessionId: String? = null,

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    val properties: String? = null,

    @Column(name = "page_url")
    val pageUrl: String? = null,

    val referrer: String? = null,

    @Column(name = "device_type")
    val deviceType: String? = null,

    val platform: String? = null,

    @Column(name = "ip_address")
    val ipAddress: String? = null,

    @Column(name = "user_agent")
    val userAgent: String? = null,

    @Column(name = "event_version", nullable = false)
    val eventVersion: Int = 1,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
