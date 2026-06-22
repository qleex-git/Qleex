package com.qleex.clientnotes.importing

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.registration.RegistrationService
import com.qleex.clientnotes.StubClientFactory
import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportPreviewRowDto
import com.qleex.clientnotes.importing.dto.ImportResultDto
import com.qleex.clientnotes.importing.entity.ImportBatch
import com.qleex.clientnotes.importing.enums.ImportRowAction
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportBatchRepository
import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserRepository
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID

/**
 * T1.2 — client-base import. Two stages: a read-only [preview] (dry-run classification, no writes)
 * and [commit] (creates clients under an import_batch). Gated behind `app.clients.import.enabled`.
 *
 * Commit semantics per CREATE row: a brand-new phone → a promotable client (findOrCreateUser, name +
 * created_by stamped); a name-only row → a STUB (cap-checked); a phone that is an EXISTING Qleex
 * account NOT already this master's client is NOT adopted (skipped) — only a booking or an explicit
 * action may pull a real account into a master's CRM. Created clients surface in the CRM via the
 * read-model's created_by stream.
 */
@Service
class ClientImportService(
    private val csvClientParser: CsvClientParser,
    private val importDedupRepository: ImportDedupRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val importProperties: ImportProperties,
    private val registrationService: RegistrationService,
    private val stubClientFactory: StubClientFactory,
    private val importBatchRepository: ImportBatchRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
) {

    @Transactional(readOnly = true)
    fun preview(masterUser: User, bytes: ByteArray): ImportPreviewDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        val masterId = resolveMasterId(masterUser)

        val parsed = csvClientParser.parse(bytes)

        // Batch phone dedup against this master's existing clients (one query, not per-row).
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)

        val seenInFile = HashSet<String>()
        val rows = parsed.rows.map { r ->
            val existingId = r.phoneE164?.let { existing[it] }
            // Record the phone FIRST (for every phone-bearing row), so a phone repeated within the
            // file is flagged DUPLICATE_IN_FILE on its 2nd+ occurrence EVEN WHEN the 1st was LINK_EXISTING.
            val repeatedInFile = r.phoneE164 != null && !seenInFile.add(r.phoneE164)
            val action = when {
                !r.usable -> ImportRowAction.SKIP
                repeatedInFile -> ImportRowAction.DUPLICATE_IN_FILE
                existingId != null -> ImportRowAction.LINK_EXISTING
                else -> ImportRowAction.CREATE // a new phone, or a name-only row (nothing to dedup)
            }
            ImportPreviewRowDto(
                rowNumber = r.rowNumber, name = r.name, phone = r.phoneRaw, email = r.email,
                action = action,
                existingClientId = if (action == ImportRowAction.LINK_EXISTING) existingId else null,
                degraded = r.degraded, issues = r.issues,
            )
        }

        return ImportPreviewDto(
            totalRows = parsed.totalRows,
            truncated = parsed.truncated,
            mappedColumns = parsed.mappedColumns,
            toCreate = rows.count { it.action == ImportRowAction.CREATE },
            toLink = rows.count { it.action == ImportRowAction.LINK_EXISTING },
            toSkip = rows.count { it.action == ImportRowAction.SKIP || it.action == ImportRowAction.DUPLICATE_IN_FILE },
            degraded = rows.count { it.degraded },
            rows = rows,
        )
    }

    @Transactional
    fun commit(masterUser: User, bytes: ByteArray, idempotencyKey: String): ImportResultDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        if (idempotencyKey.isBlank()) throw BusinessRuleException("Не указан ключ идемпотентности импорта")
        val masterId = resolveMasterId(masterUser)

        // Parse + dedup BEFORE reserving the idempotency key, so a bad file (parse error) doesn't
        // burn the key and block a corrected retry.
        val parsed = csvClientParser.parse(bytes)
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)

        // One commit per (master, key). The common double-submit is rejected here; name-only stubs
        // have no phone to dedup, so without this a re-submit would duplicate them. Reserved for 1h;
        // a mid-commit rollback leaves the key set (a deliberate, time-boxed false-block — the master
        // retries with a fresh key), which is preferable to risking a duplicate-creating retry.
        val idemKey = "import-commit:$masterId:${idempotencyKey.take(120)}"
        if (redisTemplate.opsForValue().setIfAbsent(idemKey, "1", Duration.ofHours(1)) != true) {
            throw BusinessRuleException("Этот импорт уже обрабатывается или уже выполнен")
        }

        val batch = importBatchRepository.save(ImportBatch(masterId = masterId, source = ImportSource.CSV))
        val batchId = requireNotNull(batch.id)

        val seenInFile = HashSet<String>()
        var created = 0
        var linked = 0
        var skippedExisting = 0
        var skippedDuplicate = 0
        var skippedEmpty = 0

        for (r in parsed.rows) {
            val phone = r.phoneE164
            val repeatedInFile = phone != null && !seenInFile.add(phone)
            when {
                !r.usable -> skippedEmpty++
                repeatedInFile -> skippedDuplicate++
                phone != null && existing.containsKey(phone) -> linked++ // already this master's client
                phone != null -> {
                    val (user, isNew) = registrationService.findOrCreateUser(AuthProvider.PHONE, phone, AccountContext.CLIENT)
                    if (!isNew) {
                        skippedExisting++ // existing Qleex account, not this master's client → don't adopt
                    } else {
                        user.name = r.name
                        user.createdByMasterId = masterId
                        user.importBatchId = batchId
                        userRepository.save(user)
                        created++
                    }
                }
                else -> {
                    // name-only row → cap-checked STUB tagged with this batch (usable ⇒ name non-null here)
                    stubClientFactory.createNameOnlyStub(masterId, requireNotNull(r.name), batchId)
                    created++
                }
            }
        }

        batch.createdCount = created
        importBatchRepository.save(batch)

        auditService.log(
            "CLIENT_BASE_IMPORTED", masterUser.id, "IMPORT_BATCH", batchId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "masterId" to masterId.toString(), "created" to created.toString(),
                    "linked" to linked.toString(), "skippedExistingAccount" to skippedExisting.toString(),
                    "skippedDuplicateInFile" to skippedDuplicate.toString(), "skippedEmpty" to skippedEmpty.toString(),
                ),
            ),
        )
        return ImportResultDto(batchId, created, linked, skippedExisting, skippedDuplicate, skippedEmpty)
    }

    private fun resolveMasterId(masterUser: User): UUID {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        return requireNotNull(master.id)
    }

    private fun lookupExistingByPhone(masterId: UUID, phones: Set<String>): Map<String, UUID> =
        if (phones.isEmpty()) {
            emptyMap()
        } else {
            importDedupRepository.findExistingClientPhones(masterId, phones)
                .associate { (it[0] as String) to (it[1] as UUID) }
        }
}
