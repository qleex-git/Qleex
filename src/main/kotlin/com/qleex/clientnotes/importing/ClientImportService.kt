package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportPreviewRowDto
import com.qleex.clientnotes.importing.enums.ImportRowAction
import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * T1.2 — client-base import. This stage is the DRY-RUN preview: parse the upload, dedup each row
 * against the master's existing clients (by phone) and within the file, and report what WOULD happen.
 * No data is written. The commit stage (separate) consumes the master's confirmed decisions.
 * Gated behind `app.clients.import.enabled`.
 */
@Service
class ClientImportService(
    private val csvClientParser: CsvClientParser,
    private val importDedupRepository: ImportDedupRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val importProperties: ImportProperties,
) {

    @Transactional(readOnly = true)
    fun preview(masterUser: User, bytes: ByteArray): ImportPreviewDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        val parsed = csvClientParser.parse(bytes)

        // Batch phone dedup against this master's existing clients (one query, not per-row).
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing: Map<String, UUID> =
            if (phones.isEmpty()) {
                emptyMap()
            } else {
                importDedupRepository.findExistingClientPhones(masterId, phones)
                    .associate { (it[0] as String) to (it[1] as UUID) }
            }

        val seenInFile = HashSet<String>()
        val rows = parsed.rows.map { r ->
            val existingId = r.phoneE164?.let { existing[it] }
            val action = when {
                !r.usable -> ImportRowAction.SKIP
                existingId != null -> ImportRowAction.LINK_EXISTING
                r.phoneE164 == null -> ImportRowAction.CREATE // name-only, nothing to dedup
                !seenInFile.add(r.phoneE164) -> ImportRowAction.DUPLICATE_IN_FILE // add() == false → already seen
                else -> ImportRowAction.CREATE
            }
            ImportPreviewRowDto(
                rowNumber = r.rowNumber, name = r.name, phone = r.phoneRaw, email = r.email,
                action = action, existingClientId = existingId, degraded = r.degraded, issues = r.issues,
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
}
