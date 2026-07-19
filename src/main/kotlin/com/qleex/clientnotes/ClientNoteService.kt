package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.BirthdayDto
import com.qleex.clientnotes.dto.ClientNoteDto
import com.qleex.clientnotes.dto.ClientVisitDto
import com.qleex.clientnotes.dto.MasterClientDto
import com.qleex.clientnotes.dto.MasterClientProjection
import com.qleex.clientnotes.dto.TagDto
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.clientnotes.entity.ClientNote
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class ClientNoteService(
    private val clientNoteRepository: ClientNoteRepository,
    private val clientTagAssignmentRepository: ClientTagAssignmentRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val auditService: AuditService,
    private val clientCrmAssembler: ClientCrmAssembler,
    private val clock: Clock,
) {
    @Transactional
    fun upsertNote(
        user: User,
        clientId: UUID,
        dto: UpsertClientNoteDto,
        /**
         * Import-only: write a field ONLY where the master has nothing yet. A re-import (phone book
         * first, then the YCLIENTS export) must enrich the card, never overwrite a note the master
         * typed themselves — the file is older than their own work. The wizard offers an explicit
         * "перезаписывать" switch that turns this off.
         */
        fillEmptyOnly: Boolean = false,
    ): ClientNoteDto {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        if (!userRepository.existsById(clientId)) {
            throw NotFoundException("Клиент не найден")
        }

        // Gate: a real booking history with this master, OR a client THIS master created (T1.1 — an
        // off-platform / imported client may have no booking yet, but the master must keep notes on
        // it). created_by_master_id is set only by the creating master and PERSISTS through promotion
        // (STUB→REGISTERED), so it's the durable ownership signal — don't also require STUB, else the
        // master loses note access the instant they add a phone. Load the user only on the no-history branch.
        if (!bookingRepository.existsByMasterIdAndClientId(master.id!!, clientId)) {
            val client = userRepository.findById(clientId).orElseThrow { NotFoundException("Клиент не найден") }
            val ownClient = client.createdByMasterId == master.id &&
                client.mergedIntoUserId == null // not a merged-away tombstone
            if (!ownClient) throw BusinessRuleException("Нет истории записей с этим клиентом")
        }

        // Validate birthday not in future
        if (dto.birthday != null && dto.birthday.isAfter(LocalDate.now(clock))) {
            throw BusinessRuleException("День рождения не может быть в будущем")
        }

        val hasAnyField = dto.note != null || dto.alert != null || dto.birthday != null ||
            dto.internalRating != null || dto.referralSource != null || dto.formula != null ||
            dto.clearAlert == true || dto.clearBirthday == true || dto.clearInternalRating == true ||
            dto.clearReferralSource == true || dto.clearFormula == true ||
            dto.gender != null || dto.discountPercent != null || dto.cardNumber != null ||
            dto.phoneExtra != null

        if (!hasAnyField) {
            throw BusinessRuleException("Необходимо заполнить хотя бы одно поле")
        }

        val existing = clientNoteRepository.findByMasterIdAndClientId(master.id!!, clientId)
        val note = if (existing != null) {
            // `fillEmptyOnly` guards each field independently: an import may add an email while
            // leaving a hand-written note untouched.
            fun keep(current: Any?) = fillEmptyOnly && current != null && current != ""

            if (dto.note != null && !keep(existing.note.ifEmpty { null })) existing.note = dto.note
            if (dto.alert != null && !keep(existing.alert)) existing.alert = dto.alert.ifEmpty { null }
            if (dto.clearAlert == true) existing.alert = null
            if (dto.gender != null && !keep(existing.gender)) existing.gender = dto.gender
            if (dto.discountPercent != null && !keep(existing.discountPercent)) {
                existing.discountPercent = dto.discountPercent.toShort()
            }
            if (dto.cardNumber != null && !keep(existing.cardNumber)) {
                existing.cardNumber = dto.cardNumber.trim().ifEmpty { null }
            }
            if (dto.phoneExtra != null && !keep(existing.phoneExtra)) {
                existing.phoneExtra = dto.phoneExtra.trim().ifEmpty { null }
            }
            if (dto.birthday != null && !keep(existing.birthday)) existing.birthday = dto.birthday
            if (dto.clearBirthday == true) existing.birthday = null
            if (dto.internalRating != null && !keep(existing.internalRating)) existing.internalRating = dto.internalRating.toShort()
            if (dto.clearInternalRating == true) existing.internalRating = null
            if (dto.referralSource != null && !keep(existing.referralSource)) existing.referralSource = dto.referralSource.trim().ifEmpty { null }
            if (dto.clearReferralSource == true) existing.referralSource = null
            if (dto.formula != null && !keep(existing.formula)) { existing.formula = dto.formula.trim().ifEmpty { null }; existing.formulaUpdatedAt = Instant.now(clock) }
            if (dto.clearFormula == true) { existing.formula = null; existing.formulaUpdatedAt = null }
            existing.updatedAt = Instant.now(clock)
            clientNoteRepository.save(existing)
        } else {
            val client = userRepository.findById(clientId)
                .orElseThrow { NotFoundException("Клиент не найден") }
            clientNoteRepository.save(
                ClientNote(
                    master = master,
                    client = client,
                    note = dto.note ?: "",
                    alert = dto.alert?.ifEmpty { null },
                    birthday = dto.birthday,
                    internalRating = dto.internalRating?.toShort(),
                    referralSource = dto.referralSource?.trim()?.ifEmpty { null },
                    formula = dto.formula?.trim()?.ifEmpty { null },
                    formulaUpdatedAt = if (dto.formula != null) Instant.now(clock) else null,
                    gender = dto.gender,
                    discountPercent = dto.discountPercent?.toShort(),
                    cardNumber = dto.cardNumber?.trim()?.ifEmpty { null },
                    phoneExtra = dto.phoneExtra?.trim()?.ifEmpty { null },
                    createdAt = Instant.now(clock),
                    updatedAt = Instant.now(clock),
                )
            )
        }

        auditService.log("CLIENT_NOTE_UPSERT", user.id, "CLIENT_NOTE", requireNotNull(note.id) { "persisted note has no id" }.toString())

        val tags = clientTagAssignmentRepository.findAllByMasterIdAndClientId(master.id!!, clientId)
            .map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }

        return ClientNoteDto(
            clientId = clientId,
            note = note.note,
            alert = note.alert,
            tags = tags,
            birthday = note.birthday,
            internalRating = note.internalRating?.toInt(),
            referralSource = note.referralSource,
            formula = note.formula,
            formulaUpdatedAt = note.formulaUpdatedAt,
            gender = note.gender,
            discountPercent = note.discountPercent?.toInt(),
            cardNumber = note.cardNumber,
            phoneExtra = note.phoneExtra,
            updatedAt = note.updatedAt,
        )
    }

    fun getClientCard(user: User, clientId: UUID): ClientNoteDto? {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val note = clientNoteRepository.findByMasterIdAndClientId(master.id!!, clientId)
        val tags = clientTagAssignmentRepository.findAllByMasterIdAndClientId(master.id!!, clientId)
            .map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }

        if (note == null && tags.isEmpty()) return null

        return ClientNoteDto(
            clientId = clientId,
            note = note?.note ?: "",
            alert = note?.alert,
            tags = tags,
            birthday = note?.birthday,
            internalRating = note?.internalRating?.toInt(),
            referralSource = note?.referralSource,
            formula = note?.formula,
            formulaUpdatedAt = note?.formulaUpdatedAt,
            gender = note?.gender,
            discountPercent = note?.discountPercent?.toInt(),
            cardNumber = note?.cardNumber,
            phoneExtra = note?.phoneExtra,
            updatedAt = note?.updatedAt ?: Instant.now(clock),
        )
    }

    fun getAllNotes(user: User): List<ClientNoteDto> {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val notes = clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(master.id!!)
        if (notes.isEmpty()) return emptyList()

        val clientIds = notes.map { it.client.id!! }
        val tagAssignments = clientTagAssignmentRepository
            .findAllByMasterIdAndClientIdIn(master.id!!, clientIds)
            .groupBy { it.client.id!! }

        return notes.map { note ->
            val tags = tagAssignments[note.client.id!!]
                ?.map { TagDto(id = it.tag.id!!, name = it.tag.name, color = it.tag.color) }
                ?: emptyList()

            ClientNoteDto(
                clientId = note.client.id!!,
                note = note.note,
                alert = note.alert,
                tags = tags,
                birthday = note.birthday,
                internalRating = note.internalRating?.toInt(),
                referralSource = note.referralSource,
                formula = note.formula,
                formulaUpdatedAt = note.formulaUpdatedAt,
                gender = note.gender,
                discountPercent = note.discountPercent?.toInt(),
                cardNumber = note.cardNumber,
                phoneExtra = note.phoneExtra,
                updatedAt = note.updatedAt,
            )
        }
    }

    @Transactional
    fun deleteNote(user: User, clientId: UUID) {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val deleted = clientNoteRepository.deleteByMasterIdAndClientId(master.id!!, clientId)
        if (deleted == 0L) throw NotFoundException("Заметка о клиенте не найдена")

        auditService.log("CLIENT_NOTE_DELETED", user.id, "CLIENT_NOTE", clientId.toString())
    }

    @Transactional(readOnly = true)
    fun getClientList(
        user: User,
        tagId: UUID?,
        q: String?,
        segment: ClientSegment?,
        sort: ClientSort,
        page: Int,
        size: Int,
    ): Page<MasterClientDto> {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val now = Instant.now(clock)

        // T1.2 — ALL list queries route through the native BookingClientListRepository fragment so
        // imported_visit clients + their history surface for EVERY sort/segment (the bookings-only
        // JPQL fast-path is retired). No 2000-row cap; segment naming + the LAPSED cutoff mirror
        // ClientCrmAssembler.computeSegment so the SQL filter matches the displayed segment.
        val trimmed = q?.trim()?.ifBlank { null }
        val qDigits = trimmed?.filter { it.isDigit() }?.ifBlank { null }
        // Escape LIKE wildcards in the name term so a literal % / _ matches literally (Postgres
        // default \ escape). Phone search (qDigits) is digits-only → no wildcards possible.
        val qName = trimmed?.let { TextNormalizer.escapeLike(it) }
        val lapsedCutoff = now.minus(ClientCrmAssembler.LAPSED_DAYS, ChronoUnit.DAYS)
        val projPage = bookingRepository.findClientListPage(
            master.id!!, tagId, qName, qDigits, segment?.name, lapsedCutoff, sort, page, size,
        )
        val summaries = clientCrmAssembler.assembleBatch(master.id!!, projPage.content, now)
        val phoneTails = loadPhoneTails(projPage.content.map { it.getClientId() })
        val dtos = projPage.content.mapNotNull { mapClientDto(it, summaries, phoneTails) }
        return PageImpl(dtos, PageRequest.of(page, size), projPage.totalElements)
    }

    private fun mapClientDto(
        proj: MasterClientProjection,
        summaries: Map<UUID, com.qleex.clientnotes.ClientCrmSummary>,
        phoneTails: Map<UUID, String>,
    ): MasterClientDto? = summaries[proj.getClientId()]?.let { summary ->
        MasterClientDto(
            clientId = summary.clientId,
            // T0.2 — nameless stub / Telegram clients render as «Клиент …1234» (last 4 of phone,
            // owner-scoped internal label; NOT used in the masked CSV export path).
            name = summary.name?.takeIf { it.isNotBlank() }
                ?: phoneTails[summary.clientId]?.let { "Клиент …$it" },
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
            lastServiceId = summary.lastServiceId?.toString(),
            smartLabels = summary.smartLabels,
            hasFormula = summary.hasFormula,
        )
    }

    /** T0.2 — last-4 phone digits per client (PHONE identity), for the «Клиент …1234» display
     *  fallback when a client has no name. Owner-scoped: only this master's client ids are passed in. */
    private fun loadPhoneTails(clientIds: List<UUID>): Map<UUID, String> {
        if (clientIds.isEmpty()) return emptyMap()
        val byIdentity = userAuthIdentityRepository.findAllByUserIdInAndProvider(clientIds, AuthProvider.PHONE)
            .mapNotNull { identity ->
                val uid = identity.user.id ?: return@mapNotNull null
                val tail = identity.providerUserId.filter { it.isDigit() }.takeLast(4)
                if (tail.isBlank()) null else uid to tail
            }
            .toMap()
        // T1.1 — a stub may carry a recorded phone in users.stub_phone_e164 without a PHONE identity
        // yet (e.g. imported). Fall back to it for ids the identity lookup didn't cover.
        val missing = clientIds.filter { it !in byIdentity }
        if (missing.isEmpty()) return byIdentity
        val byStub = userRepository.findByIdInAndStubPhoneE164IsNotNull(missing)
            .mapNotNull { u ->
                val uid = u.id ?: return@mapNotNull null
                val tail = (u.stubPhoneE164 ?: "").filter { it.isDigit() }.takeLast(4)
                if (tail.isBlank()) null else uid to tail
            }
            .toMap()
        return byIdentity + byStub
    }

    fun getUpcomingBirthdays(user: User, days: Int): List<BirthdayDto> {
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val notes = clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(master.id!!)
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
        val master = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        // M14 — cap at 500 visits per client (already-DESC sorted; the CRM
        // visits panel shows recent first). Heavy clients (>500 visits with
        // one master) are well into "needs manual export" territory.
        return bookingRepository.findCompletedByClientAndMasters(
            clientId, listOf(master.id!!),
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
