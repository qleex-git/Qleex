package com.qleex.notifications.transport

import com.qleex.auth.StaffAudience
import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.7 — extracted from LifecycleEmailService 570-LoC monolith.
 *
 * Export-ready notifications. Three flavours of "the file you asked
 * for is now downloadable":
 *  - `sendDataExportReady` — user-facing 152-ФЗ self-export.
 *  - `sendAuditExportReady` — admin-facing forensic audit CSV.
 *  - `sendSalonExportReady` — admin-facing salons CSV.
 *
 * All three share the same shape (download URL + expiry + size +
 * dataset-specific summary line) but target different audiences and
 * templates.
 */
@Component
class ExportEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendDataExportReady(
        to: String,
        locale: Locale,
        downloadUrl: String,
        expiresAt: Instant,
        fileSize: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = if (audience == StaffAudience.ADMIN) "data-export-ready-admin" else "data-export-ready",
            to = to,
            locale = locale,
            eventType = "DATA_EXPORT_READY",
            extras = mapOf(
                "downloadUrl" to downloadUrl,
                "expiresAt" to pipeline.formatDateTime(expiresAt, locale),
                "fileSize" to fileSize,
                "ctaUrl" to downloadUrl,
                "ctaLabel" to (if (isRu) "Скачать архив" else "Download archive"),
            ),
        )
    }

    fun sendAuditExportReady(
        to: String,
        locale: Locale,
        dateRange: String,
        rowCount: Long,
        fileSize: String,
        downloadUrl: String,
        expiresAt: Instant,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "audit-export-ready-admin",
            to = to,
            locale = locale,
            eventType = "AUDIT_EXPORT_READY_ADMIN",
            extras = mapOf(
                "dateRange" to dateRange,
                "rowCount" to rowCount.toString(),
                "fileSize" to fileSize,
                "downloadUrl" to downloadUrl,
                "expiresAt" to pipeline.formatDateTime(expiresAt, locale),
                "ctaLabel" to (if (isRu) "Скачать аудит" else "Download audit"),
            ),
        )
    }

    fun sendSalonExportReady(
        to: String,
        locale: Locale,
        salonCount: Long,
        fileSize: String,
        downloadUrl: String,
        expiresAt: Instant,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "salon-export-ready-admin",
            to = to,
            locale = locale,
            eventType = "SALON_EXPORT_READY_ADMIN",
            extras = mapOf(
                "salonCount" to salonCount.toString(),
                "fileSize" to fileSize,
                "downloadUrl" to downloadUrl,
                "expiresAt" to pipeline.formatDateTime(expiresAt, locale),
                "ctaLabel" to (if (isRu) "Скачать CSV" else "Download CSV"),
            ),
        )
    }
}
