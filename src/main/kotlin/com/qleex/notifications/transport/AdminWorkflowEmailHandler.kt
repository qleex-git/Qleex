package com.qleex.notifications.transport

import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.8 — extracted from LifecycleEmailService 515-LoC monolith.
 *
 * Admin-facing operational digest + role-management mails:
 *  - `sendModerationQueuePending` — scheduled digest of pending portfolio /
 *    review / master submissions awaiting moderator attention.
 *  - `sendAdminRoleGranted` — alert sent when SUPER_ADMIN promotes a user
 *    to a staff role (compliance trace + recipient awareness).
 *
 * Both target the ADMIN role with `*-admin` templates.
 */
@Component
class AdminWorkflowEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendModerationQueuePending(
        to: String,
        locale: Locale,
        portfolioCount: Long,
        reviewCount: Long,
        masterCount: Long,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "moderation-queue-pending-admin",
            to = to,
            locale = locale,
            eventType = "MODERATION_QUEUE_PENDING_ADMIN",
            extras = mapOf(
                "portfolioCount" to portfolioCount.toString(),
                "reviewCount" to reviewCount.toString(),
                "masterCount" to masterCount.toString(),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть очередь" else "Open queue"),
            ),
        )
    }

    fun sendAdminRoleGranted(
        to: String,
        locale: Locale,
        grantedRole: String,
        grantedBy: String,
        grantedAt: Instant,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "admin-role-granted-admin",
            to = to,
            locale = locale,
            eventType = "ADMIN_ROLE_GRANTED_ADMIN",
            extras = mapOf(
                "grantedRole" to grantedRole,
                "grantedBy" to grantedBy,
                "grantedAt" to pipeline.formatDateTime(grantedAt, locale),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть админ-панель" else "Open admin panel"),
            ),
        )
    }

    /**
     * Staff-invite onboarding mail — confirm-email link + temporary password. Sensitive: routed
     * UNTRACKED (no click-tracking that would rewrite the confirm link). Templates:
     * staff-invite-admin / staff-invite-support.
     */
    fun sendStaffInvite(
        to: String,
        locale: Locale,
        targetRole: String,
        confirmUrl: String,
        tempPassword: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val template = if (targetRole == "SUPPORT") "staff-invite-support" else "staff-invite-admin"
        return pipeline.send(
            template = template,
            to = to,
            locale = locale,
            eventType = "STAFF_INVITE",
            extras = mapOf(
                "targetRole" to targetRole,
                "confirmUrl" to confirmUrl,
                "tempPassword" to tempPassword,
                "ctaLabel" to (if (isRu) "Подтвердить почту" else "Confirm email"),
            ),
        )
    }
}
