package com.qleex.notifications

import com.qleex.notifications.entity.EmailSuppression
import com.qleex.notifications.repository.EmailSuppressionRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Account-level email suppression — the gate that protects sender reputation
 * after a hard bounce or complaint. Maintained ourselves because Yandex Postbox
 * does not provide an equivalent API (verified 2026-05-09 in
 * `yandex.cloud/ru/docs/postbox/operations/`). Audit-2026-05-09 Phase 7 part 2.
 *
 * Two surfaces:
 *  - `recordHardBounce` / `recordComplaint`: invoked from
 *    `PostboxWebhookEventDispatcher.applyBounceLike`. Idempotent on the email
 *    key — a duplicate webhook event for the same address quietly no-ops.
 *  - `isSuppressed`: hot-path check called from `EmailDeliveryService.send`
 *    BEFORE the SES SDK call. PK lookup, sub-ms.
 *
 * Email is lowercased / trimmed inside this service so callers don't have to
 * pre-normalise. The V42 CHECK constraint is the second line of defence.
 */
@Service
class EmailSuppressionService(
    private val repository: EmailSuppressionRepository,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(EmailSuppressionService::class.java)

    fun isSuppressed(email: String): Boolean {
        val key = canonical(email)
        return repository.existsByEmail(key)
    }

    @Transactional
    fun recordHardBounce(email: String, bounceSubtype: String?, sourceMessageId: String?) {
        record(EmailSuppression.Reason.HARD_BOUNCE, email, bounceSubtype, sourceMessageId)
    }

    @Transactional
    fun recordComplaint(email: String, sourceMessageId: String?) {
        record(EmailSuppression.Reason.COMPLAINT, email, bounceSubtype = null, sourceMessageId = sourceMessageId)
    }

    private fun record(
        reason: EmailSuppression.Reason,
        email: String,
        bounceSubtype: String?,
        sourceMessageId: String?,
    ) {
        val key = canonical(email)
        if (key.isBlank()) {
            log.warn("EmailSuppression: refusing to record blank email (reason={}, msgId={})", reason, sourceMessageId)
            return
        }
        try {
            repository.save(
                EmailSuppression(
                    email = key,
                    reason = reason,
                    bounceSubtype = bounceSubtype,
                    sourceMessageId = sourceMessageId,
                ),
            )
            meterRegistry.counter("notification.email.suppression.added", "reason", reason.name).increment()
            log.info("Email suppressed: reason={}, msgId={}", reason, sourceMessageId)
        } catch (e: DataIntegrityViolationException) {
            // Already suppressed (PK violation on email). Idempotent — first
            // recorder wins, subsequent webhook events for the same address
            // are no-op'd. We don't override the original `reason` because
            // a Permanent-Bounce → Complaint transition for the same email is
            // unusual and the original cause is more useful for ops triage.
            meterRegistry.counter("notification.email.suppression.dup", "reason", reason.name).increment()
        }
    }

    /**
     * Paginated read for admin ops UI. Newest-first, see [EmailSuppressionAdminController].
     */
    fun list(pageable: org.springframework.data.domain.Pageable): List<EmailSuppression> =
        repository.findAll(pageable).content

    /**
     * Reactivate a suppressed address. Returns the previously-suppressed entity so the
     * caller can audit the original suppression reason after the row is gone, or `null`
     * if the address wasn't on the list. Idempotent — second call returns null without
     * side effects.
     */
    @Transactional
    fun reactivate(email: String): EmailSuppression? {
        val key = canonical(email)
        val row = repository.findById(key).orElse(null) ?: return null
        repository.delete(row)
        meterRegistry.counter(
            "notification.email.suppression.reactivated",
            "reason", row.reason.name,
        ).increment()
        return row
    }

    companion object {
        internal fun canonical(email: String): String = email.trim().lowercase()
    }
}
