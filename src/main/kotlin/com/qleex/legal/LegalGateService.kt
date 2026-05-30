package com.qleex.legal

import com.qleex.common.exception.BusinessRuleException
import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.Period
import java.util.UUID

/**
 * Single-purpose gatekeeper for first-time-create acceptance flow.
 *
 * Implements **Guardrail 1** of the legal-doc plan: no user may register
 * without (a) a recorded **click-wrap acceptance** of PD_CONSENT at its
 * CURRENT version, and (b) a **birth-date** that proves the user is at
 * least 18 years old per server clock. Every code path that creates a
 * fresh `users` row (the six entry points in `AuthController`) calls
 * [assertAcceptanceComplete] before persisting the user.
 *
 * **Slim consent UX (2026-05-24, two iterations)** — first iteration
 * promoted AGE_DECLARATION + TERMS + PRIVACY to mandatory checkboxes;
 * second iteration (this version) dropped them to the legally-minimum
 * shape that top RU services (Yandex/VK/Ozon/Tinkoff/Sber/WB) use:
 *
 *  - **PD_CONSENT** — click-wrap mandatory (156-ФЗ от 24.06.2025 forbids
 *    browse-wrap for ПДн-consent; 152-ФЗ ст.9 requires explicit
 *    «информированное и однозначное волеизъявление»).
 *  - **TERMS** — browse-wrap (ГК ст.435 oferta; ст.438 ч.3 conclusive
 *    action — clicking «Создать аккаунт» + visible footer disclosure).
 *  - **PRIVACY** — browse-wrap (152-ФЗ ст.18.1 ч.2 publication; no
 *    consent required, disclosure sufficient).
 *  - **AGE 18+** — DOB field + server-side `Period.between` check.
 *    Verifiable data is stronger than self-attestation; 124-ФЗ doesn't
 *    require a separate checkbox for non-18+-rated services.
 *
 * Browse-wrap TERMS+PRIVACY acceptance rows are appended server-side
 * in `AuthService.completePendingRegistration` (with
 * `acceptance_mode = BROWSE`) so the full audit trail with
 * timestamp+IP+UA+request_id is preserved per document.
 */
@Service
class LegalGateService(
    private val documentRepository: LegalDocumentRepository,
    // Injected ClockConfig bean in prod; tests pass a fixed Clock to pin the
    // 18th-birthday boundary deterministically (it is legally load-bearing —
    // 152-ФЗ / 124-ФЗ — so the cutover day must be testable, not wall-clock).
    // Default mirrors ClockConfig.clock() (systemDefaultZone) AND the original
    // pre-injection LocalDate.now() — both are zone-of-the-JVM, so the day
    // boundary is unchanged on a non-UTC host.
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    /**
     * Validate the acceptance set + age for a brand-new user.
     *
     * Throws [BusinessRuleException] with a precise reason on:
     * - PD_CONSENT missing from `acceptedDocumentIds`
     * - `birthDate` null (now mandatory — UX collects it)
     * - `birthDate` in the future or less than 18 years before server today
     * - any document ID that doesn't resolve to a current non-deprecated row
     *
     * The same check runs across all six first-time-create endpoints
     * (`AuthControllerLegalGateTest` covers the matrix).
     *
     * `ageDeclared` parameter is accepted for back-compat but no longer
     * gates registration — server derives 18+ from `birthDate` directly.
     */
    fun assertAcceptanceComplete(
        acceptedDocumentIds: List<UUID>,
        @Suppress("UNUSED_PARAMETER") ageDeclared: Boolean,
        birthDate: LocalDate?,
        locale: String = "ru",
    ): List<LegalDocument> {
        if (birthDate == null) {
            throw BusinessRuleException("Укажите дату рождения для регистрации")
        }
        assertAdult(birthDate)

        if (acceptedDocumentIds.isEmpty()) {
            throw BusinessRuleException(
                "Для регистрации необходимо согласие на обработку персональных данных",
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

    /**
     * Assert that [birthDate] implies the user is at least
     * [MINIMUM_REGISTRATION_AGE] years old per the injected [clock], and is
     * not in the future. Shared by registration ([assertAcceptanceComplete])
     * and post-registration profile edits (`WhoamiController.updateMe`) so the
     * 18+ floor — and its clock source — lives in exactly one place.
     *
     * Throws [BusinessRuleException] (future date / sub-18); returns normally
     * for an adult.
     */
    fun assertAdult(birthDate: LocalDate) {
        val today = LocalDate.now(clock)
        if (birthDate.isAfter(today)) {
            throw BusinessRuleException("Дата рождения не может быть в будущем")
        }
        val years = Period.between(birthDate, today).years
        if (years < MINIMUM_REGISTRATION_AGE) {
            throw BusinessRuleException("Сервис доступен с $MINIMUM_REGISTRATION_AGE лет")
        }
    }

    companion object {
        const val MINIMUM_REGISTRATION_AGE = 18
    }
}
