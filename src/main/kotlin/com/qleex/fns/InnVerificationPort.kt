package com.qleex.fns

import com.qleex.masters.enums.TaxStatus
import java.time.Instant
import java.time.LocalDate

/**
 * Asynchronous verification of self-declared ИНН against an authoritative
 * source. Implementations:
 *
 *  - [FnsNpdStatusAdapter]    — primary for tax_status=NPD; calls public
 *                                 statusnpd.nalog.ru endpoint (free, 2 req/min).
 *  - [DaDataInnVerificationAdapter] (future) — fallback / IP+OOO verification.
 *
 * Result is sealed so the caller distinguishes:
 *  - Verified            → write `inn_verified_at` + `inn_verified_via`
 *  - StatusMismatch      → master claims NPD but ФНС says no — flag account
 *                            for admin review, do not auto-publish to catalog
 *  - PermanentFailure    → bad ИНН, retry pointless
 *  - TransientFailure    → schedule retry
 */
interface InnVerificationPort {

    /**
     * Probe the authoritative registry for a given ИНН.
     *
     * @param inn       self-declared ИНН (10 digits ООО, 12 НПД/ИП). Caller
     *                  must have already passed checksum validation
     *                  (InnValidator).
     * @param taxStatus declared status — implementation may dispatch to
     *                  different endpoints based on this.
     * @param requestDate effective date for the check (default: today).
     */
    fun verify(
        inn: String,
        taxStatus: TaxStatus,
        requestDate: LocalDate = LocalDate.now(),
    ): InnVerificationResult
}

sealed interface InnVerificationResult {
    val checkedAt: Instant

    /** ИНН registered, declared status matches. */
    data class Verified(
        override val checkedAt: Instant,
        val provider: String, // "FNS_NPD" | "DADATA"
        val fullName: String? = null,
        val registeredAt: LocalDate? = null,
    ) : InnVerificationResult

    /** ИНН exists but declared status doesn't match registry. */
    data class StatusMismatch(
        override val checkedAt: Instant,
        val message: String,
    ) : InnVerificationResult

    /** Permanent failure — invalid ИНН, no point retrying. */
    data class PermanentFailure(
        override val checkedAt: Instant,
        val reason: String,
    ) : InnVerificationResult

    /** Transient failure — 5xx, timeout, 429 — schedule retry. */
    data class TransientFailure(
        override val checkedAt: Instant,
        val reason: String,
    ) : InnVerificationResult
}
