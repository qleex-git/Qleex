package com.qleex.calendarsync.dto

import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.PiiLocality
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.util.UUID

/** Connect an external calendar. The `secret` (CalDAV app-password) is encrypted before persistence. */
data class ConnectCalendarDto(
    @field:NotNull val provider: CalendarProvider,
    /** CalDAV collection URL — required for the CalDAV providers (Yandex/Apple/generic). */
    val caldavUrl: String? = null,
    val username: String? = null,
    @field:NotBlank val secret: String,
    val direction: SyncDirection = SyncDirection.BOTH,
)

/** A connected calendar as shown to the master — NEVER includes the credential. */
data class CalendarSyncAccountDto(
    val id: UUID,
    val provider: CalendarProvider,
    val piiLocality: PiiLocality,
    val direction: SyncDirection,
    val status: SyncAccountStatus,
    val caldavUrl: String?,
    val username: String?,
    val lastSyncedAt: Instant?,
    val lastError: String?,
) {
    companion object {
        fun from(account: CalendarSyncAccount) = CalendarSyncAccountDto(
            id = requireNotNull(account.id) { "CalendarSyncAccount not persisted" },
            provider = account.provider,
            piiLocality = account.piiLocality,
            direction = account.direction,
            status = account.status,
            caldavUrl = account.caldavUrl,
            username = account.username,
            lastSyncedAt = account.lastSyncedAt,
            lastError = account.lastError,
        )
    }
}
