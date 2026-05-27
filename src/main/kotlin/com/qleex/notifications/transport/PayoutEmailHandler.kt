package com.qleex.notifications.transport

import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.5 — extracted from LifecycleEmailService 650-LoC monolith.
 *
 * Payout-domain emails: master-facing settlement-settings verification
 * + rejection, and admin-facing batch completion summary.
 *
 * The 2 master mails (`payout-settings-{verified,rejected}-master`)
 * fire from the SettlementSettings KYC review flow. The single admin
 * mail (`payout-batch-complete-admin`) is the post-batch operator
 * summary including pass/fail counts.
 */
@Component
class PayoutEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendPayoutSettingsVerified(
        to: String,
        locale: Locale,
        verifiedAt: Instant,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "payout-settings-verified-master",
            to = to,
            locale = locale,
            eventType = "PAYOUT_SETTINGS_VERIFIED_MASTER",
            extras = mapOf(
                "verifiedAt" to pipeline.formatDateTime(verifiedAt, locale),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть выплаты" else "Open payouts"),
            ),
        )
    }

    fun sendPayoutSettingsRejected(
        to: String,
        locale: Locale,
        rejectedAt: Instant,
        rejectReason: String?,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val extras = mutableMapOf<String, Any?>(
            "rejectedAt" to pipeline.formatDateTime(rejectedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Обновить реквизиты" else "Update details"),
        )
        if (!rejectReason.isNullOrBlank()) extras["rejectReason"] = rejectReason
        return pipeline.send(
            template = "payout-settings-rejected-master",
            to = to,
            locale = locale,
            eventType = "PAYOUT_SETTINGS_REJECTED_MASTER",
            extras = extras,
        )
    }

    fun sendPayoutBatchComplete(
        to: String,
        locale: Locale,
        processedCount: Long,
        succeededCount: Long,
        failedCount: Long,
        totalAmountFormatted: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "payout-batch-complete-admin",
            to = to,
            locale = locale,
            eventType = "PAYOUT_BATCH_COMPLETE_ADMIN",
            extras = mapOf(
                "hasFailures" to (failedCount > 0),
                "allSucceeded" to (failedCount == 0L),
                "processedCount" to processedCount.toString(),
                "succeededCount" to succeededCount.toString(),
                "failedCount" to failedCount.toString(),
                "totalAmount" to totalAmountFormatted,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть цикл" else "Open batch"),
            ),
        )
    }
}
