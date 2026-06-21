package com.qleex.salons

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.TextNormalizer
import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.dto.BirthdayDto
import com.qleex.clientnotes.dto.ClientVisitDto
import com.qleex.clientnotes.dto.MasterClientDto
import com.qleex.clientnotes.dto.MasterClientProjection
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SalonClientService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val clientCrmAssembler: ClientCrmAssembler,
    private val clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository,
    private val clock: Clock,
) {

    fun getClientList(
        user: User,
        salonMasterId: UUID?,
        tagId: UUID?,
        q: String?,
        segment: ClientSegment?,
        sort: ClientSort,
        page: Int,
        size: Int,
    ): Page<MasterClientDto> {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        val ownerProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val ownerMasterId = ownerProfile.id!!

        val allSalonMasterIds = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
            .mapNotNull { it.id }

        if (allSalonMasterIds.isEmpty()) {
            return PageImpl(emptyList(), PageRequest.of(page, size), 0)
        }

        val sortBy = when (sort) {
            ClientSort.LAST_VISIT_DESC -> Sort.by(Sort.Direction.DESC, "lastVisitAt")
            ClientSort.NAME_ASC -> Sort.by(Sort.Direction.ASC, "clientName")
            ClientSort.SPEND_DESC -> Sort.by(Sort.Direction.DESC, "totalSpendKopecks")
            ClientSort.RATING_DESC -> Sort.by(Sort.Direction.DESC, "totalVisits") // approximation
        }
        val pageable = PageRequest.of(page, size, sortBy)

        val projectionPage: Page<MasterClientProjection> = when {
            salonMasterId != null -> {
                // Validate salonMasterId belongs to this salon
                if (salonMasterId !in allSalonMasterIds) throw NotFoundException("Мастер салона не найден")
                bookingRepository.findDistinctClientsBySingleSalonMaster(salonMasterId, pageable)
            }
            tagId != null -> bookingRepository.findDistinctClientsBySalonMastersAndTag(allSalonMasterIds, ownerMasterId, tagId, pageable)
            !q.isNullOrBlank() -> bookingRepository.findDistinctClientsBySalonMastersAndName(allSalonMasterIds, TextNormalizer.escapeLike(q.trim()), pageable)
            else -> bookingRepository.findDistinctClientsBySalonMasters(allSalonMasterIds, pageable)
        }

        val now = Instant.now(clock)
        val targetIds = if (salonMasterId != null) listOf(salonMasterId) else allSalonMasterIds
        val summaries = clientCrmAssembler.assembleBatchForSalon(ownerMasterId, targetIds, projectionPage.content, now)

        var clients = projectionPage.content.mapNotNull { proj ->
            val summary = summaries[proj.getClientId()] ?: return@mapNotNull null
            MasterClientDto(
                clientId = summary.clientId,
                name = summary.name,
                avatarUrl = summary.avatarUrl,
                note = summary.note,
                noteExcerpt = summary.noteExcerpt,
                alert = summary.alert,
                tags = summary.tags,
                internalRating = summary.internalRating,
                birthday = summary.birthday,
                referralSource = summary.referralSource,
                segment = summary.segment,
                riskLevel = summary.riskLevel,
                totalVisits = summary.totalVisits,
                totalSpendRubles = summary.totalSpendRubles,
                avgSpendRubles = summary.avgSpendRubles,
                avgVisitIntervalDays = summary.avgVisitIntervalDays,
                predictedNextVisit = summary.predictedNextVisit,
                overdueByDays = summary.overdueByDays,
                lastVisitAt = summary.lastVisitAt,
                lastVisitNotes = summary.lastVisitNotes,
                smartLabels = summary.smartLabels,
                hasFormula = summary.hasFormula,
            )
        }

        if (segment != null) {
            clients = clients.filter { it.segment == segment }
            // Approximate total: in-memory filter may reduce count vs DB page total
            return PageImpl(clients, pageable, clients.size.toLong())
        }

        return PageImpl(clients, pageable, projectionPage.totalElements)
    }

    fun getBirthdays(user: User, days: Int): List<BirthdayDto> {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        val ownerProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        // Birthdays are stored in client_notes owned by the salon owner's master_id
        val notes = clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(ownerProfile.id!!)
            .filter { it.birthday != null }
        val today = LocalDate.now(clock)

        return notes.mapNotNull { note ->
            val bd = note.birthday!!
            val thisYearBd = bd.withYear(today.year)
            val nextBd = if (thisYearBd.isBefore(today)) thisYearBd.plusYears(1) else thisYearBd
            val daysUntil = ChronoUnit.DAYS.between(today, nextBd).toInt()

            if (daysUntil in 0..days) {
                BirthdayDto(
                    clientId = note.client.id!!,
                    name = note.client.name,
                    birthday = bd,
                    daysUntil = daysUntil,
                )
            } else {
                null
            }
        }.sortedBy { it.daysUntil }
    }

    fun getClientVisits(user: User, clientId: UUID): List<ClientVisitDto> {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        val salonMasterIds = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salon.id!!)
            .mapNotNull { it.id }

        if (salonMasterIds.isEmpty()) return emptyList()

        // M14 — cap at 500 visits per client across all salon masters.
        // Same reasoning as ClientNoteService: salon CRM panel shows recent
        // first; deeper historical analysis goes through CSV export.
        return bookingRepository.findCompletedByClientAndSalonMasters(
            clientId, salonMasterIds,
            org.springframework.data.domain.PageRequest.of(0, 500),
        )
            .map { b ->
                ClientVisitDto(
                    bookingId = b.id!!,
                    startsAt = b.startsAt,
                    endsAt = b.endsAt,
                    serviceTitle = b.service.name,
                    priceRubles = b.servicePriceSnapshotKopecks / 100,
                    status = b.status.name,
                    masterNote = b.masterNote,
                    salonMasterName = b.salonMaster?.displayName,
                )
            }
    }
}
