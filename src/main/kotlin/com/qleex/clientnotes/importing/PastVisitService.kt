package com.qleex.clientnotes.importing

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.importing.dto.AddPastVisitDto
import com.qleex.clientnotes.importing.entity.ImportedVisit
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportedVisitRepository
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * T1.2 — manual past-visit entry: a master records a historical visit for one of THEIR clients
 * ("оцифровать бумажный блокнот"). Writes an `imported_visit(source=MANUAL)` — NOT a booking (a
 * back-dated booking would violate the no_master_double_booking GIST). Surfaces in the CRM via
 * `client_visit_unified`. Gated behind `app.clients.import.enabled`.
 */
@Service
class PastVisitService(
    private val userRepository: UserRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val importedVisitRepository: ImportedVisitRepository,
    private val importProperties: ImportProperties,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {

    @Transactional
    fun addPastVisit(masterUser: User, clientId: UUID, dto: AddPastVisitDto): ImportedVisit {
        if (!importProperties.enabled) {
            throw BusinessRuleException("Импорт клиентов отключён")
        }
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        if (dto.startsAt.isAfter(Instant.now(clock))) {
            throw BusinessRuleException("Прошлый визит не может быть в будущем")
        }

        val client = userRepository.findById(clientId).orElseThrow { NotFoundException("Клиент не найден") }
        // Ownership: a booking with this master, OR a live client THIS master created. created_by
        // persists through promotion (STUB→REGISTERED) → don't require STUB, else the master can't add
        // a past visit to a client they just promoted by adding a phone.
        val owns = bookingRepository.existsByMasterIdAndClientId(masterId, clientId) ||
            (client.createdByMasterId == masterId && client.mergedIntoUserId == null)
        if (!owns) throw NotFoundException("Клиент не найден")

        val serviceName = TextNormalizer.normalizeOrNull(dto.serviceName, 200)
            ?: throw BusinessRuleException("Укажите название услуги")

        val visit = importedVisitRepository.save(
            ImportedVisit(
                masterId = masterId,
                clientId = clientId,
                serviceName = serviceName,
                startsAt = dto.startsAt,
                priceKopecks = dto.price.toLong() * 100, // rubles → kopecks (Long; never Int)
                source = ImportSource.MANUAL,
            ),
        )
        auditService.log(
            "CLIENT_PAST_VISIT_ADDED", masterUser.id, "IMPORTED_VISIT", requireNotNull(visit.id).toString(),
            objectMapper.writeValueAsString(mapOf("masterId" to masterId.toString(), "clientId" to clientId.toString())),
        )
        return visit
    }
}
