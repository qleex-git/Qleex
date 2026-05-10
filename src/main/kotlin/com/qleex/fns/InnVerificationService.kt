package com.qleex.fns

import com.qleex.audit.AuditService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Orchestrator for async ИНН verification (Sprint 4 Phase A).
 *
 * Called from:
 *   - [com.qleex.masters.MasterTaxStatusService.declareTaxStatus] — fires
 *     [verifyAsync] after a master picks НПД/ИП/ООО + checksum-validated
 *     ИНН (the master then sees «ИНН не подтверждён» badge until this
 *     resolves).
 *   - [InnVerificationRetryScheduler] — every 15 minutes for masters
 *     where the previous attempt was a transient failure.
 *
 * Persistence semantics on each terminal state:
 *
 *   Verified         → inn_verified_at = checkedAt, inn_verified_via = provider.
 *                      No further attempts.
 *   StatusMismatch   → inn_verify_last_error = "STATUS_MISMATCH:..." and
 *                      inn_verify_next_attempt_at = NULL — admin review.
 *                      Audit: MASTER_INN_VERIFY_FAILED.
 *   PermanentFailure → inn_verify_last_error = reason and
 *                      inn_verify_next_attempt_at = NULL — admin review.
 *                      Audit: MASTER_INN_VERIFY_FAILED.
 *   TransientFailure → inn_verify_next_attempt_at = now + exponential
 *                      backoff (5min × 2^(attempts-1), capped at 24h).
 *                      Audit: MASTER_INN_VERIFY_RETRY.
 *
 * NOT_NPD masters (taxStatus = IP / OOO) are deferred to Phase B
 * (DaData adapter — separate API key, separate budget).
 */
@Service
class InnVerificationService(
    private val masterProfileRepository: MasterProfileRepository,
    private val fnsNpdStatusAdapter: FnsNpdStatusAdapter,
    private val auditService: AuditService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(InnVerificationService::class.java)

    /**
     * Fire-and-forget async verification — called from MasterTaxStatusService
     * right after the master saves their tax-status declaration.
     */
    @Async("verificationExecutor")
    fun verifyAsync(masterProfileId: UUID) {
        try {
            verifyAndPersist(masterProfileId)
        } catch (e: Exception) {
            log.warn("Async ИНН verification failed for master {}: {}", masterProfileId, e.message, e)
        }
    }

    /**
     * Synchronous verification + persistence. Called from [verifyAsync] and
     * from the retry scheduler. Idempotent — if the profile is already
     * verified, returns without HTTP call.
     */
    @Transactional
    fun verifyAndPersist(masterProfileId: UUID) {
        val profile = masterProfileRepository.findById(masterProfileId).orElse(null)
            ?: run {
                log.warn("Master profile {} not found for ИНН verification", masterProfileId)
                return
            }

        if (profile.innVerifiedAt != null) {
            log.debug("Master {} already verified — skipping", masterProfileId)
            return
        }

        val inn = profile.inn ?: run {
            log.debug("Master {} has no ИНН declared — skipping", masterProfileId)
            return
        }

        // Increment counter BEFORE the call so a hung HTTP doesn't allow infinite
        // retries through scheduler restart.
        profile.innVerifyAttempts += 1

        // Phase A — only NPD verification. IP/OOO routes through DaData (Phase B,
        // not yet implemented). For non-NPD masters we don't run any verification
        // at all today — they remain inn_verified_at = null and the UI shows
        // «ИНН не подтверждён», which is correct pre-DaData state.
        if (profile.taxStatus != TaxStatus.NPD) {
            log.debug(
                "Master {} taxStatus={} — DaData verification not implemented yet (Phase B)",
                masterProfileId, profile.taxStatus,
            )
            // Reset counter to avoid increment-without-result
            profile.innVerifyAttempts -= 1
            return
        }

        val result = fnsNpdStatusAdapter.verify(inn, profile.taxStatus)

        when (result) {
            is InnVerificationResult.Verified -> {
                profile.innVerifiedAt = result.checkedAt
                profile.innVerifiedVia = result.provider
                profile.innVerifyLastError = null
                profile.innVerifyNextAttemptAt = null
                emitAudit("MASTER_INN_VERIFIED", profile, "provider=${result.provider}")
            }
            is InnVerificationResult.StatusMismatch -> {
                profile.innVerifyLastError = "STATUS_MISMATCH:${result.message}"
                profile.innVerifyNextAttemptAt = null
                emitAudit("MASTER_INN_VERIFY_FAILED", profile, "STATUS_MISMATCH")
            }
            is InnVerificationResult.PermanentFailure -> {
                profile.innVerifyLastError = result.reason
                profile.innVerifyNextAttemptAt = null
                emitAudit("MASTER_INN_VERIFY_FAILED", profile, result.reason)
            }
            is InnVerificationResult.TransientFailure -> {
                profile.innVerifyLastError = result.reason
                profile.innVerifyNextAttemptAt = result.checkedAt.plusSeconds(
                    backoffSeconds(profile.innVerifyAttempts),
                )
                emitAudit(
                    "MASTER_INN_VERIFY_RETRY",
                    profile,
                    "${result.reason} (attempt ${profile.innVerifyAttempts})",
                )
            }
        }

        masterProfileRepository.save(profile)
    }

    /**
     * Exponential backoff: 5min × 2^(attempts-1), capped at 24 hours.
     * attempts=1 → 300s (5min); attempts=2 → 600s; attempts=3 → 1200s; ...
     * attempts=9 → 76800s ≈ 21h; attempts=10 → 86400s = 24h hard cap.
     */
    private fun backoffSeconds(attempts: Int): Long {
        val exponent = (attempts - 1).coerceIn(0, 8)
        val base = 300L shl exponent
        return base.coerceAtMost(86_400L)
    }

    private fun emitAudit(action: String, profile: MasterProfile, reason: String) {
        auditService.log(
            action = action,
            actorId = profile.user.id,
            entityType = "MasterProfile",
            entityId = profile.id?.toString(),
            metadata = """{"taxStatus":"${profile.taxStatus.name}","innMasked":"${maskInn(profile.inn ?: "")}","attempts":${profile.innVerifyAttempts}}""",
            reason = reason,
        )
    }

    private fun maskInn(inn: String): String =
        if (inn.length >= 6) inn.take(4) + "*".repeat(inn.length - 6) + inn.takeLast(2)
        else "*".repeat(inn.length)
}
