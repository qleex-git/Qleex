package com.qleex.legal

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.legal.dto.LegalDocumentDto
import com.qleex.legal.dto.UserLegalAcceptanceDto
import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.entity.UserLegalAcceptance
import com.qleex.legal.enums.AcceptanceMode
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.legal.repository.UserLegalAcceptanceRepository
import com.qleex.security.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.MDC
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Read + write surface for legal-document acceptances.
 *
 * Read methods drive the registration form (fetch current docs to display)
 * and the re-acceptance modal (find outdated mandatory docs). Write methods
 * record acceptances atomically with full audit trail (Guardrail 2).
 */
@Service
class LegalDocumentService(
    private val documentRepository: LegalDocumentRepository,
    private val acceptanceRepository: UserLegalAcceptanceRepository,
    private val auditService: AuditService,
    private val clientIpResolver: ClientIpResolver,
    private val clock: Clock,
) {
    fun getCurrentDocuments(locale: String = "ru"): List<LegalDocumentDto> =
        documentRepository.findCurrentByLocale(locale).map(LegalDocumentDto::from)

    fun getUserAcceptances(userId: UUID): List<UserLegalAcceptanceDto> {
        val rows = acceptanceRepository.findByUserIdOrderByAcceptedAtDesc(userId)
        if (rows.isEmpty()) return emptyList()
        // Resolve types once via a single batch lookup.
        val docIds = rows.map { it.documentId }.distinct()
        val typeByDocId = documentRepository.findAllById(docIds).associateBy(
            keySelector = { it.id!! },
            valueTransform = { it.type },
        )
        return rows.map { acc ->
            val type = typeByDocId[acc.documentId]
                ?: error("Acceptance ${acc.id} references unknown document ${acc.documentId}")
            UserLegalAcceptanceDto.from(acc, type)
        }
    }

    /**
     * Record acceptance of the given documents for the user. Atomic — all
     * documents accepted in one transaction; any failure rolls back.
     *
     * Each acceptance row carries `userId`, `documentId`, `documentVersion`
     * (denormalised for immutability), `acceptedAt`, `ipAddress`,
     * `userAgent`, `requestId` — all seven Guardrail 2 fields.
     *
     * Also emits a `LEGAL_ACCEPTED` audit-event per document so the
     * existing tamper-evident audit chain (V25) cross-references the
     * acceptance.
     */
    @Transactional
    fun recordAcceptance(
        userId: UUID,
        documentIds: List<UUID>,
        request: HttpServletRequest?,
    ): List<UserLegalAcceptanceDto> {
        if (documentIds.isEmpty()) {
            throw BusinessRuleException("documentIds must not be empty")
        }

        val docs = documentRepository.findAllById(documentIds).toList()
        if (docs.size != documentIds.size) {
            val missing = documentIds.toSet() - docs.mapNotNull { it.id }.toSet()
            throw NotFoundException("Documents not found: $missing")
        }

        return recordAcceptanceForDocs(userId, docs, request)
    }

    /**
     * Internal overload that skips the document re-fetch when the caller has
     * already resolved the documents (typically from
     * [LegalGateService.assertAcceptanceComplete] which returns the resolved
     * list). Closes the race window where a document could be deprecated
     * between the gate check and the recorder fetch in the same transaction.
     */
    /**
     * Persist acceptance rows for each [doc], optionally tagging the
     * acceptance mode (CLICK vs BROWSE) per-document via [modesByDocId].
     *
     * Doc IDs not present in [modesByDocId] default to [AcceptanceMode.CLICK]
     * — that's the historical / safest mode, matching every pre-V65 row.
     *
     * **CRITICAL legal invariant** (156-ФЗ + Roskomnadzor 2025-2026): never
     * pass [AcceptanceMode.BROWSE] for `PD_CONSENT`, `AGE_DECLARATION`, or
     * any marketing-related document. ПДн consent must be an explicit
     * affirmative act. Browse-wrap is only legal for civil-law oferta
     * acceptance (Terms of Use; Privacy Policy is publication, no row
     * needed). The check is enforced here as a fail-fast guard so a future
     * caller mistake surfaces at write time, not as a 700k₽ inspection.
     */
    @Transactional
    fun recordAcceptanceForDocs(
        userId: UUID,
        docs: List<LegalDocument>,
        request: HttpServletRequest?,
        modesByDocId: Map<UUID, AcceptanceMode> = emptyMap(),
    ): List<UserLegalAcceptanceDto> {
        if (docs.isEmpty()) {
            throw BusinessRuleException("docs must not be empty")
        }

        val ipAddress = request?.let(clientIpResolver::resolve)
        val userAgent = request?.getHeader("User-Agent")?.take(MAX_UA_LENGTH)
        val requestId = MDC.get("requestId")
        val now = Instant.now(clock)

        val saved = docs.map { doc ->
            val docId = requireNotNull(doc.id)
            val mode = modesByDocId[docId] ?: AcceptanceMode.CLICK
            // BROWSE only legal for civil-law oferta types — guard fail-fast.
            require(mode == AcceptanceMode.CLICK || doc.type in BROWSE_ELIGIBLE_TYPES) {
                "AcceptanceMode.BROWSE is not legal for document type ${doc.type} " +
                    "(152-ФЗ ст.9 requires affirmative click for ПДн consent / age / marketing)"
            }
            val acceptance = UserLegalAcceptance(
                userId = userId,
                documentId = docId,
                documentVersion = doc.version,
                acceptedAt = now,
                ipAddress = ipAddress,
                userAgent = userAgent,
                requestId = requestId,
                acceptanceMode = mode,
            )
            val persisted = acceptanceRepository.save(acceptance)
            auditService.log(
                action = "LEGAL_ACCEPTED",
                actorId = userId,
                entityType = "LegalDocument",
                entityId = doc.id.toString(),
                metadata = """{"type":"${doc.type.name}","version":${doc.version},"locale":"${doc.locale}","mode":"${mode.name}"}""",
                ipAddress = ipAddress,
                userAgent = userAgent,
                requestId = requestId,
            )
            UserLegalAcceptanceDto.from(persisted, doc.type)
        }

        return saved
    }

    /**
     * Withdraw acceptance of the latest active row for the given document
     * type. Sets `withdrawnAt` + `withdrawalReason`. Used by the account-
     * deletion flow and (eventually) by an explicit "I revoke my consent"
     * UI.
     */
    @Transactional
    fun withdrawAcceptance(
        userId: UUID,
        documentType: LegalDocumentType,
        reason: String?,
        request: HttpServletRequest?,
        locale: String = "ru",
    ) {
        val doc = documentRepository.findCurrent(documentType, locale)
            ?: throw NotFoundException("No current $documentType document for locale $locale")

        val activeRows = acceptanceRepository.findByUserIdOrderByAcceptedAtDesc(userId)
            .filter { it.documentId == doc.id && it.withdrawnAt == null }

        if (activeRows.isEmpty()) {
            throw BusinessRuleException("No active acceptance to withdraw for ${documentType.name}")
        }

        val now = Instant.now(clock)
        activeRows.forEach { row ->
            row.withdrawnAt = now
            row.withdrawalReason = reason?.take(MAX_REASON_LENGTH)
            acceptanceRepository.save(row)
        }

        auditService.log(
            action = "LEGAL_WITHDRAWN",
            actorId = userId,
            entityType = "LegalDocument",
            entityId = doc.id.toString(),
            reason = reason,
            metadata = """{"type":"${documentType.name}","version":${doc.version}}""",
            ipAddress = request?.let(clientIpResolver::resolve),
            userAgent = request?.getHeader("User-Agent")?.take(MAX_UA_LENGTH),
            requestId = MDC.get("requestId"),
        )
    }

    /**
     * Document types where the user's latest active acceptance is below
     * the current version. Drives the Sprint 4 re-acceptance modal.
     *
     * Iteration 2 (2026-05-24): we recheck both the click-wrap mandatory
     * type (PD_CONSENT) and the browse-wrap signup types (TERMS, PRIVACY)
     * — even though the latter aren't required at the gate, the user did
     * accept their previous versions and the audit row tracks it. A
     * version bump in T&C/Privacy must surface the re-acceptance modal so
     * the user re-affirms (or the system rejects continued use).
     */
    fun requiresReacceptance(userId: UUID, locale: String = "ru"): Set<LegalDocumentType> {
        val outdated = mutableSetOf<LegalDocumentType>()
        val typesToCheck = LegalDocumentType.MANDATORY_AT_SIGNUP +
            LegalDocumentType.BROWSE_WRAP_AT_SIGNUP
        for (type in typesToCheck) {
            val current = documentRepository.findCurrent(type, locale) ?: continue
            val highestAccepted = acceptanceRepository.findHighestAcceptedVersion(userId, type, locale) ?: 0
            if (highestAccepted < current.version) {
                outdated += type
            }
        }
        return outdated
    }

    companion object {
        private const val MAX_UA_LENGTH = 512
        private const val MAX_REASON_LENGTH = 500

        /**
         * Document types where browse-wrap (BROWSE mode) acceptance is
         * legally defensible — civil-law oferta acceptance per ГК ст.435.
         * Everything else (ПДн consent, age declaration, marketing) MUST
         * be CLICK to satisfy 152-ФЗ ст.9 ч.2.
         */
        private val BROWSE_ELIGIBLE_TYPES = setOf(
            LegalDocumentType.TERMS,
            LegalDocumentType.PRIVACY,
        )
    }
}
