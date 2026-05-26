package com.qleex.notifications.entity

import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.MapsId
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

/**
 * Stage 5 — user-level singleton for quiet-hours + future user-level
 * notification settings. Backed by table `user_notification_settings`
 * (V71). Per-channel toggles continue to live on [NotificationPreference]
 * (per-channel grain UQ `(user_id, channel)`).
 *
 * The three quiet-hours columns are atomic: all three NULL = no window
 * set; all three NOT NULL = window active. Mixed state is rejected by
 * the DB CHECK constraint and the service layer.
 *
 * Time zone is stored as the IANA tz id (e.g. "Europe/Moscow") rather
 * than an offset because DST changes the offset within a year; the
 * window calculation converts `now` instant → user tz → LocalTime via
 * [java.time.ZonedDateTime] (see [QuietHoursWindow]).
 */
@Entity
@Table(name = "user_notification_settings")
class UserNotificationSettings(
    @Id
    @Column(name = "user_id")
    val userId: UUID,

    @OneToOne(fetch = FetchType.LAZY)
    @MapsId
    @JoinColumn(name = "user_id")
    val user: User,

    @Column(name = "quiet_hours_start")
    var quietHoursStart: LocalTime? = null,

    @Column(name = "quiet_hours_end")
    var quietHoursEnd: LocalTime? = null,

    @Column(name = "quiet_hours_tz")
    var quietHoursTz: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
) {
    fun hasQuietHours(): Boolean =
        quietHoursStart != null && quietHoursEnd != null && quietHoursTz != null
}
