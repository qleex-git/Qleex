package com.qleex.waitlist.dto

import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class AddToWaitlistDto(
    @field:NotNull val masterId: UUID,
    @field:NotNull val serviceId: UUID,
    @field:NotNull val desiredDate: LocalDate,
    val desiredTimeFrom: LocalTime? = null,
    val desiredTimeTo: LocalTime? = null,
) {
    init {
        require((desiredTimeFrom == null) == (desiredTimeTo == null)) {
            "Both time bounds required or neither"
        }
        if (desiredTimeFrom != null && desiredTimeTo != null) {
            require(desiredTimeFrom < desiredTimeTo) {
                "desiredTimeFrom must be before desiredTimeTo"
            }
        }
    }
}

data class WaitlistEntryDto(
    val id: UUID,
    val masterId: UUID,
    val masterDisplayName: String,
    val serviceId: UUID,
    val serviceName: String,
    val desiredDate: LocalDate,
    val desiredTimeFrom: LocalTime?,
    val desiredTimeTo: LocalTime?,
    val status: WaitlistEntryStatus,
    val offerExpiresAt: Instant?,
    val createdAt: Instant,
) {
    companion object {
        fun from(entry: WaitlistEntry) = WaitlistEntryDto(
            id = entry.id!!,
            masterId = entry.master.id!!,
            masterDisplayName = entry.master.displayName,
            serviceId = entry.service.id!!,
            serviceName = entry.service.name,
            desiredDate = entry.desiredDate,
            desiredTimeFrom = entry.desiredTimeFrom,
            desiredTimeTo = entry.desiredTimeTo,
            status = entry.status,
            offerExpiresAt = entry.offerExpiresAt,
            createdAt = entry.createdAt,
        )
    }
}

/**
 * T2.1 — the master-facing view of ONE queue entry (who is waiting on me, for what, when). Distinct
 * from [WaitlistEntryDto] (client-facing, carries master display name): here the master sees the
 * CLIENT's name/avatar + the FIFO [position]. The client opted into this master's queue, so showing
 * their name is within the relationship (no extra consent needed); phone/email are NOT exposed.
 */
data class MasterWaitlistEntryDto(
    val id: UUID,
    val position: Int,
    val clientId: UUID,
    val clientName: String?,
    val clientAvatarUrl: String?,
    val serviceId: UUID,
    val serviceName: String,
    val desiredDate: LocalDate,
    val desiredTimeFrom: LocalTime?,
    val desiredTimeTo: LocalTime?,
    val status: WaitlistEntryStatus,
    val offerExpiresAt: Instant?,
    val createdAt: Instant,
) {
    companion object {
        fun from(entry: WaitlistEntry, position: Int) = MasterWaitlistEntryDto(
            id = entry.id!!,
            position = position,
            clientId = entry.client.id!!,
            clientName = entry.client.name,
            clientAvatarUrl = entry.client.avatarUrl,
            serviceId = entry.service.id!!,
            serviceName = entry.service.name,
            desiredDate = entry.desiredDate,
            desiredTimeFrom = entry.desiredTimeFrom,
            desiredTimeTo = entry.desiredTimeTo,
            status = entry.status,
            offerExpiresAt = entry.offerExpiresAt,
            createdAt = entry.createdAt,
        )
    }
}

/** Outcome of a master-initiated "offer this idle gap to the queue" (T2.1). */
enum class ManualOfferStatus {
    /** An offer was issued to the top eligible client. */
    OFFERED,

    /** Nobody in the queue can be matched to an available slot on this day. */
    NO_MATCH,

    /** An offer for this master+date is already outstanding (one at a time). */
    OFFER_PENDING,

    /** The requested day is in the past. */
    PAST_DATE,

    /** The waitlist feature is disabled (app.waitlist.enabled=false). */
    DISABLED,
}

data class ManualOfferResultDto(
    val status: ManualOfferStatus,
    /** The client the offer went to (only when status == OFFERED). */
    val offeredClientName: String? = null,
)

data class WaitlistNotificationData(
    val entryId: UUID,
    val clientId: UUID,
    val clientChatId: Long?,
    val masterId: UUID,
    val masterProfileId: UUID,
    val masterDisplayName: String,
    val masterSlug: String?,
    val serviceId: UUID,
    val serviceName: String,
    val desiredDate: LocalDate,
    val masterTimezone: String,
)
