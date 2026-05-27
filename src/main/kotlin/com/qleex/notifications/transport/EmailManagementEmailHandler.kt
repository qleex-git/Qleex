package com.qleex.notifications.transport

import com.qleex.auth.StaffAudience
import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.4 — extracted from LifecycleEmailService 720-LoC monolith.
 *
 * Email management flows — add-email-verify, change-email-OTP, change
 * alert (24h revert window), change confirmation, revert confirmation.
 *
 * These are tightly coupled: each step in the multi-step email-change
 * UX has one mail, and all five share the per-template i18n contract
 * (heading + intro come from RU/EN bundles; extras carry the dynamic
 * values like code / mask / revert URL / timestamps).
 */
@Component
class EmailManagementEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendEmailAddVerify(
        to: String,
        locale: Locale,
        code: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("email-add-verify", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_ADD_VERIFY",
            extras = mapOf(
                "code" to code,
                "ttlText" to (if (isRu) "Код действует 5 минут." else "The code is valid for 5 minutes."),
                "didNotRequest" to (
                    if (isRu)
                        "Если вы не запрашивали привязку — проигнорируйте это письмо."
                    else
                        "If you didn't request this attachment, ignore this email."
                    ),
            ),
        )
    }

    /** OTP code email for changing the verified email to a new address. */
    fun sendEmailChangeOtp(
        to: String,
        locale: Locale,
        code: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("email-change-verify", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_VERIFY",
            extras = mapOf(
                "code" to code,
                "ttlText" to (if (isRu) "Код действует 5 минут." else "The code is valid for 5 minutes."),
                "didNotRequest" to (
                    if (isRu)
                        "Если вы не запрашивали смену — проигнорируйте это письмо."
                    else
                        "If you didn't request this change, ignore this email."
                    ),
            ),
        )
    }

    /**
     * Security alert sent to OLD email when a change is confirmed. Carries the
     * revert link. New email is masked (`n***@example.com`) per plan §9.7 — a
     * compromise of OLD inbox must not also reveal the takeover target.
     */
    fun sendEmailChangeAlert(
        to: String,
        locale: Locale,
        maskedNewEmail: String,
        revertUrl: String,
        revertExpiresAt: Instant,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("email-change-alert", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_ALERT",
            extras = mapOf(
                "maskedNewEmail" to maskedNewEmail,
                "revertExpiresAt" to pipeline.formatDateTime(revertExpiresAt, locale),
                "ctaUrl" to revertUrl,
                "ctaLabel" to (if (isRu) "Отменить смену" else "Cancel the change"),
                "revertHelp" to (
                    if (isRu)
                        "Ссылка одноразовая и действует 24 часа. После этого срока email останется новым."
                    else
                        "The link is single-use and valid for 24 hours. After that the email change becomes permanent."
                    ),
            ),
        )
    }

    /** Final confirmation sent to BOTH addresses after change is committed. */
    fun sendEmailChangedConfirmed(
        to: String,
        locale: Locale,
        oldEmail: String,
        newEmail: String,
        changedAt: Instant,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        return pipeline.send(
            template = pipeline.templateFor("email-changed-confirmed", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGED_CONFIRMED",
            extras = mapOf(
                "oldEmail" to oldEmail,
                "newEmail" to newEmail,
                "changedAt" to pipeline.formatDateTime(changedAt, locale),
            ),
        )
    }

    /** Sent to BOTH addresses after a successful revert via the alert link. */
    fun sendEmailReverted(
        to: String,
        locale: Locale,
        restoredEmail: String,
        revertedAt: Instant,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        return pipeline.send(
            template = pipeline.templateFor("email-reverted", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_REVERTED",
            extras = mapOf(
                "restoredEmail" to restoredEmail,
                "revertedAt" to pipeline.formatDateTime(revertedAt, locale),
            ),
        )
    }
}
