package com.qleex.clientnotes

import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.MasterClientProjection
import com.qleex.clientnotes.dto.TagDto
import com.qleex.clientnotes.enums.ClientRiskLevel
import com.qleex.clientnotes.enums.ClientSegment
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

data class ClientCrmSummary(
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
    val lastServiceId: UUID? = null,
    val hasFormula: Boolean = false,
    val smartLabels: List<String> = emptyList(),
)

@Component
class ClientCrmAssembler(
    private val clientNoteRepository: ClientNoteRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {
    companion object {
        const val NOTE_EXCERPT_MAX = 100
        const val LAPSED_DAYS = 60L
        const val RISK_LOW_DAYS = 45L
        const val RISK_MEDIUM_DAYS = 60L
        const val OVERDUE_HIGH_DAYS = 14L
    }

    fun assembleBatch(
        masterId: UUID,
        projections: List<MasterClientProjection>,
        now: Instant,
    ): Map<UUID, ClientCrmSummary> {
        val clientIds = projections.map { it.getClientId() }
        if (clientIds.isEmpty()) return emptyMap()

        val noteMap = clientNoteRepository.findAllByMasterIdAndClientIdIn(masterId, clientIds)
            .associateBy { it.client.id!! }
        val tagAssignments = clientTagAssignmentRepository.findAllByMasterIdAndClientIdIn(masterId, clientIds)
            .groupBy { it.client.id!! }
        val visitDates = bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(clientIds, masterId)
            .groupBy { it.getClientId() }
        val lastNotes = bookingRepository.findLastMasterNoteByClientIdsAndMaster(clientIds, masterId)
            .associateBy { it.getClientId() }
        val lastServices = bookingRepository.findLastServiceIdByClientIdsAndMaster(clientIds, masterId)
            .associateBy({ it.getClientId() }, { it.getServiceId() })

        return projections.associate { proj ->
            val cid = proj.getClientId()
            val note = noteMap[cid]
            val tags = tagAssignments[cid]?.map {
                TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color)
            } ?: emptyList()
            val dates = visitDates[cid]?.map { it.getStartsAt() }?.sorted() ?: emptyList()
            val lastNote = lastNotes[cid]?.getMasterNote()

            val totalVisits = proj.getTotalVisits().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val totalSpendKopecks = proj.getTotalSpendKopecks()
            val totalSpendRubles = totalSpendKopecks / 100
            val avgSpendRubles = if (totalVisits > 0) totalSpendRubles / totalVisits else 0L
            val avgInterval = computeInterval(dates)
            val predicted = computePrediction(proj.getLastVisitAt(), avgInterval)
            val overdueByDays = computeOverdue(predicted, now)

            val segment = computeSegment(totalVisits, proj.getLastVisitAt(), now)
            val riskLevel = computeRiskLevel(totalVisits, proj.getLastVisitAt(), predicted, overdueByDays, now)

            cid to ClientCrmSummary(
                clientId = cid,
                name = proj.getClientName(),
                avatarUrl = proj.getClientAvatarUrl(),
                note = note?.note,
                noteExcerpt = note?.note?.let { truncate(it, NOTE_EXCERPT_MAX) },
                alert = note?.alert,
                tags = tags,
                internalRating = note?.internalRating?.toInt(),
                birthday = note?.birthday,
                referralSource = note?.referralSource,
                segment = segment,
                riskLevel = riskLevel,
                totalVisits = totalVisits,
                totalSpendRubles = totalSpendRubles,
                avgSpendRubles = avgSpendRubles,
                avgVisitIntervalDays = avgInterval,
                predictedNextVisit = predicted,
                overdueByDays = overdueByDays,
                lastVisitAt = proj.getLastVisitAt(),
                lastVisitNotes = lastNote,
                lastServiceId = lastServices[cid],
                hasFormula = note?.formula != null,
                smartLabels = computeSmartLabels(note?.internalRating?.toInt(), totalVisits, totalSpendRubles, riskLevel, segment, note?.birthday, now),
            )
        }
    }

    /**
     * Salon-scoped assembly: notes/tags by ownerMasterId, visit data by salonMasterIds.
     */
    fun assembleBatchForSalon(
        ownerMasterId: UUID,
        salonMasterIds: List<UUID>,
        projections: List<MasterClientProjection>,
        now: Instant,
    ): Map<UUID, ClientCrmSummary> {
        val clientIds = projections.map { it.getClientId() }
        if (clientIds.isEmpty()) return emptyMap()

        val noteMap = clientNoteRepository.findAllByMasterIdAndClientIdIn(ownerMasterId, clientIds)
            .associateBy { it.client.id!! }
        val tagAssignments = clientTagAssignmentRepository.findAllByMasterIdAndClientIdIn(ownerMasterId, clientIds)
            .groupBy { it.client.id!! }
        val visitDates = bookingRepository.findCompletedVisitDatesByClientIdsAndSalonMasters(clientIds, salonMasterIds)
            .groupBy { it.getClientId() }
        val lastNotes = bookingRepository.findLastMasterNoteByClientIdsAndSalonMasters(clientIds, salonMasterIds)
            .associateBy { it.getClientId() }

        return projections.associate { proj ->
            val cid = proj.getClientId()
            val note = noteMap[cid]
            val tags = tagAssignments[cid]?.map {
                TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color)
            } ?: emptyList()
            val dates = visitDates[cid]?.map { it.getStartsAt() }?.sorted() ?: emptyList()
            val lastNote = lastNotes[cid]?.getMasterNote()

            val totalVisits = proj.getTotalVisits().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val totalSpendKopecks = proj.getTotalSpendKopecks()
            val totalSpendRubles = totalSpendKopecks / 100
            val avgSpendRubles = if (totalVisits > 0) totalSpendRubles / totalVisits else 0L
            val avgInterval = computeInterval(dates)
            val predicted = computePrediction(proj.getLastVisitAt(), avgInterval)
            val overdueByDays = computeOverdue(predicted, now)

            val segment = computeSegment(totalVisits, proj.getLastVisitAt(), now)
            val riskLevel = computeRiskLevel(totalVisits, proj.getLastVisitAt(), predicted, overdueByDays, now)

            cid to ClientCrmSummary(
                clientId = cid,
                name = proj.getClientName(),
                avatarUrl = proj.getClientAvatarUrl(),
                note = note?.note,
                noteExcerpt = note?.note?.let { truncate(it, NOTE_EXCERPT_MAX) },
                alert = note?.alert,
                tags = tags,
                internalRating = note?.internalRating?.toInt(),
                birthday = note?.birthday,
                referralSource = note?.referralSource,
                segment = segment,
                riskLevel = riskLevel,
                totalVisits = totalVisits,
                totalSpendRubles = totalSpendRubles,
                avgSpendRubles = avgSpendRubles,
                avgVisitIntervalDays = avgInterval,
                predictedNextVisit = predicted,
                overdueByDays = overdueByDays,
                lastVisitAt = proj.getLastVisitAt(),
                lastVisitNotes = lastNote,
                hasFormula = note?.formula != null,
                smartLabels = computeSmartLabels(note?.internalRating?.toInt(), totalVisits, totalSpendRubles, riskLevel, segment, note?.birthday, now),
            )
        }
    }

    fun assembleSlim(
        masterId: UUID,
        clientId: UUID,
        clientName: String?,
        now: Instant,
    ): ClientCrmSlim {
        val note = clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)
        val tags = clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)
            .map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }

        val completed = bookingRepository.countCompletedByClientIdsAndMaster(listOf(clientId), masterId)
        val totalVisits = completed.firstOrNull()?.getCount()?.toInt() ?: 0

        val lastNotes = bookingRepository.findLastMasterNoteByClientIdsAndMaster(listOf(clientId), masterId)
        val lastNote = lastNotes.firstOrNull()?.getMasterNote()

        val visitDates = bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(listOf(clientId), masterId)
            .map { it.getStartsAt() }.sorted()
        val lastVisitAt = visitDates.lastOrNull()

        val segment = computeSegment(totalVisits, lastVisitAt, now)

        return ClientCrmSlim(
            segment = segment,
            alert = note?.alert,
            tags = tags,
            internalRating = note?.internalRating?.toInt(),
            lastVisitNotes = lastNote,
            totalVisits = totalVisits,
        )
    }

    fun computeSmartLabels(
        internalRating: Int?,
        totalVisits: Int,
        totalSpendRubles: Long,
        riskLevel: ClientRiskLevel,
        segment: ClientSegment,
        birthday: LocalDate?,
        now: Instant,
    ): List<String> {
        val labels = mutableListOf<String>()
        if (internalRating != null && internalRating >= 4 && totalVisits >= 5) labels += "VIP"
        if (riskLevel == ClientRiskLevel.HIGH) labels += "AT_RISK"
        if (birthday != null && isBirthdaySoon(birthday, now)) labels += "BIRTHDAY_SOON"
        if (totalVisits <= 1 && segment != ClientSegment.LAPSED) labels += "NEW"
        if (totalSpendRubles >= 10_000L) labels += "HIGH_SPENDER"
        return labels
    }

    private fun isBirthdaySoon(birthday: LocalDate, now: Instant): Boolean {
        val today = now.atZone(java.time.ZoneOffset.UTC).toLocalDate()
        val thisYearBd = birthday.withYear(today.year)
        val nextBd = if (thisYearBd.isBefore(today)) thisYearBd.plusYears(1) else thisYearBd
        return java.time.temporal.ChronoUnit.DAYS.between(today, nextBd) in 0..7
    }

    fun computeSegment(totalVisits: Int, lastVisitAt: Instant?, now: Instant): ClientSegment {
        if (lastVisitAt != null && ChronoUnit.DAYS.between(lastVisitAt, now) >= LAPSED_DAYS) {
            return ClientSegment.LAPSED
        }
        return when {
            totalVisits == 0 -> ClientSegment.NEW
            totalVisits in 1..3 -> ClientSegment.RETURNING
            else -> ClientSegment.LOYAL
        }
    }

    fun computeRiskLevel(
        totalVisits: Int,
        lastVisitAt: Instant?,
        predictedNextVisit: LocalDate?,
        overdueByDays: Int?,
        now: Instant,
    ): ClientRiskLevel {
        if (totalVisits == 0) return ClientRiskLevel.LOW

        if (overdueByDays != null && overdueByDays >= OVERDUE_HIGH_DAYS.toInt()) return ClientRiskLevel.HIGH
        if (overdueByDays != null && overdueByDays in 1..<OVERDUE_HIGH_DAYS.toInt()) return ClientRiskLevel.MEDIUM

        if (predictedNextVisit != null) return ClientRiskLevel.LOW

        val daysSinceLast = lastVisitAt?.let { ChronoUnit.DAYS.between(it, now) } ?: return ClientRiskLevel.LOW
        return when {
            daysSinceLast <= RISK_LOW_DAYS -> ClientRiskLevel.LOW
            daysSinceLast <= RISK_MEDIUM_DAYS -> ClientRiskLevel.MEDIUM
            else -> ClientRiskLevel.HIGH
        }
    }

    fun computeInterval(dates: List<Instant>): Int? {
        if (dates.size < 2) return null
        val sorted = dates.sorted()
        val intervals = sorted.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }
        return (intervals.sum() / intervals.size).toInt().coerceAtLeast(1)
    }

    fun computePrediction(lastVisitAt: Instant?, avgIntervalDays: Int?): LocalDate? {
        if (lastVisitAt == null || avgIntervalDays == null) return null
        return lastVisitAt.plus(avgIntervalDays.toLong(), ChronoUnit.DAYS)
            .atZone(ZoneOffset.UTC).toLocalDate()
    }

    fun computeOverdue(predictedNextVisit: LocalDate?, now: Instant): Int? {
        if (predictedNextVisit == null) return null
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val days = ChronoUnit.DAYS.between(predictedNextVisit, today).toInt()
        return if (days > 0) days else null
    }

    fun exportClientList(masterId: UUID, cap: Int): List<ClientExportRow> {
        val result = mutableListOf<ClientExportRow>()
        val pageSize = cap.coerceAtMost(200)
        var pageNum = 0
        val now = Instant.now(clock)

        while (result.size < cap) {
            val page = bookingRepository.findDistinctClientsByMaster(masterId, PageRequest.of(pageNum, pageSize))
            if (page.isEmpty) break
            val summaries = assembleBatch(masterId, page.content, now)

            for (proj in page.content) {
                if (result.size >= cap) break
                val summary = summaries[proj.getClientId()] ?: continue
                result.add(toExportRow(summary))
            }
            pageNum++
        }
        return result
    }

    /**
     * Salon-scoped export: pulls distinct clients across all salon masters and
     * assembles them with the salon owner's notes/tags. Mirrors [exportClientList]
     * but uses the salon-aware repository + assembler methods so a salon owner
     * who is not themselves a master-with-bookings still gets a populated export.
     */
    fun exportClientListForSalon(ownerMasterId: UUID, salonMasterIds: List<UUID>, cap: Int): List<ClientExportRow> {
        if (salonMasterIds.isEmpty()) return emptyList()
        val result = mutableListOf<ClientExportRow>()
        val pageSize = cap.coerceAtMost(200)
        var pageNum = 0
        val now = Instant.now(clock)

        while (result.size < cap) {
            val page = bookingRepository.findDistinctClientsBySalonMasters(salonMasterIds, PageRequest.of(pageNum, pageSize))
            if (page.isEmpty) break
            val summaries = assembleBatchForSalon(ownerMasterId, salonMasterIds, page.content, now)

            for (proj in page.content) {
                if (result.size >= cap) break
                val summary = summaries[proj.getClientId()] ?: continue
                result.add(toExportRow(summary))
            }
            pageNum++
        }
        return result
    }

    private fun toExportRow(summary: ClientCrmSummary): ClientExportRow =
        ClientExportRow(
            clientId = summary.clientId,
            clientName = summary.name,
            tags = summary.tags.map { it.name },
            segment = summary.segment,
            totalVisits = summary.totalVisits,
            lastVisitAt = summary.lastVisitAt,
            birthday = summary.birthday,
            internalRating = summary.internalRating?.toShort(),
            note = summary.note,
        )

    private fun truncate(text: String, maxLen: Int): String =
        if (text.length <= maxLen) text else text.take(maxLen) + "…"
}

data class ClientCrmSlim(
    val segment: ClientSegment,
    val alert: String?,
    val tags: List<TagDto>,
    val internalRating: Int?,
    val lastVisitNotes: String?,
    val totalVisits: Int,
)

data class ClientExportRow(
    val clientId: UUID,
    val clientName: String?,
    val tags: List<String>,
    val segment: ClientSegment?,
    val totalVisits: Int,
    val lastVisitAt: Instant?,
    val birthday: LocalDate?,
    val internalRating: Short?,
    val note: String?,
)
