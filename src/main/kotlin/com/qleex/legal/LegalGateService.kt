package com.qleex.legal

import com.qleex.common.exception.BusinessRuleException
import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.Period
import java.util.UUID

/**
 * Single-purpose gatekeeper for first-time-create acceptance flow.
 *
 * Implements **Guardrail 1** of the legal-doc plan: no user may register
 * without recorded acceptances of TERMS + PRIVACY + PD_CONSENT +
 * AGE_DECLARATION at their CURRENT versions. Every code path that creates
 * a fresh `users` row (the six entry points in `AuthController`) calls
 * [assertAcceptanceComplete] before persisting the user.
 *
 * Birth-date validation: if supplied, must be ≥18 years before today.
 * Birth-date is NOT a substitute for the AGE_DECLARATION acceptance —
 * it's a personalisation hint. The legally-binding 18+ assertion is
 * the AGE_DECLARATION row in `user_legal_acceptances`.
 */
@Service
class LegalGateService(
    private val documentRepository: LegalDocumentRepository,
) {
    /**
     * Validate the acceptance set + age declaration for a brand-new user.
     *
     * Throws [BusinessRuleException] with a precise reason on:
     * - any mandatory document type missing from `acceptedDocumentIds`
     * - `ageDeclared == false`
     * - `birthDate` set and less than 18 years before today
     * - any document ID that doesn't resolve to a current non-deprecated row
     *
     * The same check runs across all six first-time-create endpoints
     * (`AuthControllerLegalGateTest` covers the matrix).
     */
    fun assertAcceptanceComplete(
        acceptedDocumentIds: List<UUID>,
        ageDeclared: Boolean,
        birthDate: LocalDate?,
        locale: String = "ru",
    ): List<LegalDocument> {
        if (!ageDeclared) {
            throw BusinessRuleException("Подтвердите, что вам исполнилось 18 лет")
        }

        if (birthDate != null) {
            val today = LocalDate.now()
            if (birthDate.isAfter(today)) {
                throw BusinessRuleException("Дата рождения не может быть в будущем")
            }
            val years = Period.between(birthDate, today).years
            if (years < MINIMUM_REGISTRATION_AGE) {
                throw BusinessRuleException("Сервис доступен с $MINIMUM_REGISTRATION_AGE лет")
            }
        }

        if (acceptedDocumentIds.isEmpty()) {
            throw BusinessRuleException(
                "Для регистрации необходимо принять условия пользования и политику обработки персональных данных",
            )
        }

        // Resolve document IDs once and bucket by type. Documents must be
        // current (not deprecated) and match the requested locale —
        // otherwise the acceptance is meaningless ("user accepted v1 but
        // current is v3").
        val resolved = documentRepository.findAllById(acceptedDocumentIds).toList()
        if (resolved.size != acceptedDocumentIds.size) {
            throw BusinessRuleException("Один или несколько документов не найдены")
        }

        val byType = resolved.groupBy { it.type }
        val currentByType = LegalDocumentType.MANDATORY_AT_SIGNUP.associateWith { type ->
            documentRepository.findCurrent(type, locale)
                ?: throw BusinessRuleException(
                    "Документ ${type.name} не опубликован. Обратитесь в поддержку.",
                )
        }

        for (mandatoryType in LegalDocumentType.MANDATORY_AT_SIGNUP) {
            val accepted = byType[mandatoryType]
            if (accepted.isNullOrEmpty()) {
                throw BusinessRuleException(
                    "Не принят обязательный документ: ${mandatoryType.name}",
                )
            }
            val currentVersion = currentByType.getValue(mandatoryType).version
            val acceptedVersions = accepted.map { it.version }
            if (currentVersion !in acceptedVersions) {
                throw BusinessRuleException(
                    "Принят устаревший документ ${mandatoryType.name}; перезагрузите страницу регистрации",
                )
            }
        }

        return resolved
    }

    companion object {
        const val MINIMUM_REGISTRATION_AGE = 18
    }
}
