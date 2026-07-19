package com.qleex.clientnotes.dto

import com.qleex.clientnotes.enums.ClientGender
import com.qleex.clientnotes.enums.ClientRiskLevel
import com.qleex.clientnotes.enums.ClientSegment
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class ClientNoteDto(
    val clientId: UUID,
    val note: String,
    val alert: String?,
    val tags: List<TagDto>,
    val birthday: LocalDate?,
    val internalRating: Int?,
    val referralSource: String?,
    val formula: String?,
    val formulaUpdatedAt: Instant?,
    val updatedAt: Instant,
    // V73 — client-card attributes an import can bring in from a competing CRM.
    val gender: ClientGender? = null,
    val discountPercent: Int? = null,
    val cardNumber: String? = null,
    val phoneExtra: String? = null,
)

data class UpsertClientNoteDto(
    @field:Size(max = 2000) val note: String? = null,
    @field:Size(max = 500) val alert: String? = null,
    val birthday: LocalDate? = null,
    @field:Min(1) @field:Max(5) val internalRating: Int? = null,
    @field:Size(max = 100) val referralSource: String? = null,
    @field:Size(max = 5000) val formula: String? = null,
    val clearAlert: Boolean? = false,
    val clearBirthday: Boolean? = false,
    val clearInternalRating: Boolean? = false,
    val clearReferralSource: Boolean? = false,
    val clearFormula: Boolean? = false,
    // V73 — client-card attributes carried by every competing CRM's export.
    val gender: ClientGender? = null,
    @field:Min(0) @field:Max(100) val discountPercent: Int? = null,
    @field:Size(max = 64) val cardNumber: String? = null,
    @field:Size(max = 20) val phoneExtra: String? = null,
)

data class TagDto(
    val id: UUID,
    val name: String,
    val color: String?,
)

data class CreateTagDto(
    @field:NotBlank @field:Size(max = 30) val name: String,
    val color: String? = null,
)

data class UpdateTagDto(
    @field:Size(max = 30) val name: String? = null,
    val color: String? = null,
)

data class UpdateBookingNoteDto(
    @field:Size(max = 500) val note: String?,
)

data class MasterClientDto(
    val clientId: UUID,
    val name: String?,
    val avatarUrl: String?,
    val note: String?,
    val noteExcerpt: String?,
    val alert: String?,
    val tags: List<TagDto>,
    val internalRating: Int?,
    val birthday: LocalDate?,
    val referralSource: String?,
    val segment: ClientSegment,
    val riskLevel: ClientRiskLevel,
    val totalVisits: Int,
    val totalSpendRubles: Long,
    val avgSpendRubles: Long,
    val avgVisitIntervalDays: Int?,
    val predictedNextVisit: LocalDate?,
    val overdueByDays: Int?,
    val lastVisitAt: Instant?,
    val lastVisitNotes: String?,
    /** The client's most-recent COMPLETED service — preselected by «Записать». Null if no past visit. */
    val lastServiceId: String? = null,
    val lastSalonMasterName: String? = null,
    val smartLabels: List<String> = emptyList(),
    val hasFormula: Boolean = false,
)

data class BirthdayDto(
    val clientId: UUID,
    val name: String?,
    val birthday: LocalDate,
    val daysUntil: Int,
)

data class ClientVisitDto(
    val bookingId: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val serviceTitle: String,
    val priceRubles: Long,
    val status: String,
    val masterNote: String?,
    val salonMasterName: String?,
)

// --- Projections ---

interface MasterClientProjection {
    fun getClientId(): UUID
    fun getClientName(): String?
    fun getClientAvatarUrl(): String?
    fun getTotalVisits(): Long
    fun getTotalSpendKopecks(): Long
    fun getLastVisitAt(): Instant?
}

interface VisitDateProjection {
    fun getClientId(): UUID
    fun getStartsAt(): Instant
}

interface LastVisitNoteProjection {
    fun getClientId(): UUID
    fun getMasterNote(): String
}

/** Each client's most-recent COMPLETED booking's service — for the «Записать» last-service preselect. */
interface LastServiceProjection {
    fun getClientId(): UUID
    fun getServiceId(): UUID
}
