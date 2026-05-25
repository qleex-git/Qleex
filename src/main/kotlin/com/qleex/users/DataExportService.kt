package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Service
class DataExportService(
    private val collector: DataExportCollector,
    private val assembler: DataExportAssembler,
    private val serializer: DataExportSerializer,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {

    /**
     * Synchronous 152-ФЗ ст. 14 subject-access export. Returns a ZIP of the
     * user's data as a point-in-time snapshot.
     *
     * **Export ↔ deletion race (Stage 3 review note).** This call is NOT
     * transactionally ordered against [AccountDeletionService.finalizeOne].
     * A user can:
     *  1. Request deletion → `status=PENDING_DELETION` (30-day grace window)
     *  2. Call `/me/data-export` during the grace window → ZIP captures PII
     *  3. Deletion finalises at the next 03:00 cron → DB rows purged
     *
     * The exported ZIP becomes a user-held copy of data the platform
     * believes it has erased. This is intrinsic to any synchronous
     * export-before-erasure system, not a defect to fix in code. The
     * privacy notice + in-app export UI must state explicitly that
     * exported files persist outside platform retention controls.
     */
    fun export(user: User): ByteArray {
        reserveExportSlot(user)

        val raw = collector.collect(user)
        val dto = assembler.assemble(raw, user)
        val zip = serializer.serializeToZip(dto)

        auditService.log(
            action = "DATA_EXPORT_COMPLETED",
            actorId = user.id,
            metadata = objectMapper.writeValueAsString(mapOf("sizeBytes" to zip.size)),
        )

        return zip
    }

    @Transactional
    fun reserveExportSlot(user: User) {
        val fresh = userRepository.findByIdForUpdate(user.id!!)
            ?: throw NotFoundException("User not found")
        val now = Instant.now(clock)
        val cooldownUntil = fresh.lastDataExportAt?.plus(Duration.ofHours(24))
        if (cooldownUntil != null && now.isBefore(cooldownUntil)) {
            throw BusinessRuleException(
                "Экспорт данных доступен не чаще одного раза в 24 часа",
                ErrorCode.DATA_EXPORT_RATE_LIMITED,
                mapOf("nextAvailableAt" to cooldownUntil.toString()),
            )
        }
        fresh.lastDataExportAt = now
        userRepository.save(fresh)
    }
}
