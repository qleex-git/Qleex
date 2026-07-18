package com.qleex.citywaitlist.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * CLIENT-side city demand signal — a visitor (anonymous or authenticated) asking to be notified when
 * masters become available in a city that currently has none.
 *
 * Distinct from the MASTER/supply-side city-request feature (`com.qleex.waitlist` is per-slot; V68
 * `master_city_requests` is off-platform masters). This is the demand side only.
 *
 * [userId] is a raw nullable FK column — mirroring [com.qleex.audit.AuditEvent.actorId] — NULL for
 * anonymous subscribers, the user's id when a valid JWT is present. Dedup for authenticated rows is
 * enforced by the partial unique index `uq_city_waitlist_authed` (see V71). The Kotlin property is
 * named [query]; the column is `search_query` to avoid the SQL keyword and read clearer in the DB.
 */
@Entity
@Table(name = "city_waitlist_subscriptions")
class CityWaitlistSubscription(
    @Column(name = "user_id")
    val userId: UUID? = null,

    @Column(name = "city_name", nullable = false)
    val cityName: String,

    @Column(name = "city_slug")
    val citySlug: String? = null,

    @Column(name = "search_query")
    val query: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
