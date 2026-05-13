package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.LegalProperties
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.postbox.PostboxProperties
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Direct-send (synchronous, non-outbox) lifecycle / security emails. Mirrors the
 * [OtpEmailService] pattern: rendering + transport via the same pipeline, but each method
 * carries its own template + model shape because these flows fire from many different
 * services (AuthService, AccountDeletionFinalizer, DataExportService, …) and do not need
 * the outbox-driven retry semantics of booking notifications.
 *
 * Why sync over outbox:
 *  - **Security alerts** (password change, new-device login) — user must see the alert
 *    within seconds so they can react to a compromise; an outbox lag of even minutes
 *    defeats the purpose.
 *  - **Compliance signals** (account-deletion-confirmed, data-export-ready) — 152-ФЗ
 *    requires user acknowledgement at the moment of action; queue-then-eventually doesn't
 *    satisfy the regulation cleanly.
 *  - **Welcome** — frequent enough that retry isn't worth complexity; if the first send
 *    fails the user's first impression is already lost, no replay helps.
 *
 * Configuration set is always `TRANSACTIONAL_UNTRACKED` for security / account-lifecycle —
 * tracking open / click on a "password changed" alert would log a sensitive trail that
 * users wouldn't expect, regardless of their ANALYTICS consent. Mirrors the OtpEmailService
 * reasoning. Categories that need engagement metrics (welcome A/B, etc.) are explicitly
 * out of scope until product asks for them.
 */
@Service
class LifecycleEmailService(
    private val renderer: EmailTemplateRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val legal: LegalProperties,
    private val postboxProperties: PostboxProperties,
) {
    /**
     * [to] is the recipient email. The user's preferred [locale] drives both subject and
     * body translation; the per-template `intro` / `recoveryWindowText` strings carry the
     * RU/EN copy hard-coded here because they're security-sensitive (mistranslation could
     * confuse a panicked user) and rare enough not to justify a separate i18n bundle layer.
     */
    fun sendPasswordChanged(
        to: String,
        locale: Locale,
        changedAt: Instant,
        requesterContext: String,
        recoveryUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "password-changed",
            to = to,
            locale = locale,
            eventType = "PASSWORD_CHANGED",
            extras = mapOf(
                "heading" to (if (isRu) "Пароль изменён" else "Your password was changed"),
                "intro" to (if (isRu) "Если это были вы — ничего делать не нужно." else "If this was you — no action required."),
                "changedAt" to formatDateTime(changedAt, locale),
                "requesterContext" to requesterContext,
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to (if (isRu) "Это был не я" else "This wasn't me"),
            ),
        )
    }

    fun sendNewDeviceLogin(
        to: String,
        locale: Locale,
        deviceLabel: String,
        locationLabel: String,
        signInAt: Instant,
        recoveryUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "new-device-login",
            to = to,
            locale = locale,
            eventType = "NEW_DEVICE_LOGIN",
            extras = mapOf(
                "heading" to (if (isRu) "Новый вход в аккаунт" else "Sign-in from a new device"),
                "intro" to (if (isRu) "В ваш Qleex только что вошли с нового устройства." else "Someone just signed in to your Qleex account from a new device."),
                "deviceLabel" to deviceLabel,
                "locationLabel" to locationLabel,
                "signInAt" to formatDateTime(signInAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to (if (isRu) "Это был не я" else "This wasn't me"),
            ),
        )
    }

    fun sendWelcome(
        to: String,
        locale: Locale,
        userDisplayName: String,
        catalogUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "account-welcome",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_WELCOME",
            extras = mapOf(
                "heading" to (if (isRu) "Добро пожаловать в Qleex" else "Welcome to Qleex"),
                "intro" to (if (isRu)
                    "Найдите своего мастера и запишитесь в один тап. Платформа объединяет проверенных специалистов индустрии красоты в одном приложении."
                else
                    "Find your master and book in one tap. Qleex brings together verified beauty professionals in one app."),
                "userDisplayName" to userDisplayName,
                "ctaUrl" to catalogUrl,
                "ctaLabel" to (if (isRu) "Найти мастера" else "Find a master"),
            ),
        )
    }

    fun sendAccountDeleted(
        to: String,
        locale: Locale,
        requestedAt: Instant,
        deletedAt: Instant,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "account-deletion-confirmed",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_DELETED",
            extras = mapOf(
                "heading" to (if (isRu) "Аккаунт удалён" else "Account deleted"),
                "intro" to (if (isRu)
                    "Ваш аккаунт Qleex полностью удалён, персональные данные очищены."
                else
                    "Your Qleex account has been fully deleted and your personal data erased."),
                "requestedAt" to formatDateTime(requestedAt, locale),
                "deletedAt" to formatDateTime(deletedAt, locale),
                "recoveryWindowText" to (if (isRu)
                    "Восстановление аккаунта больше невозможно. Если вы захотите вернуться — потребуется создать новый."
                else
                    "Account recovery is no longer possible. If you wish to return, you'll need to create a new account."),
            ),
        )
    }

    fun sendDataExportReady(
        to: String,
        locale: Locale,
        downloadUrl: String,
        expiresAt: Instant,
        fileSize: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "data-export-ready",
            to = to,
            locale = locale,
            eventType = "DATA_EXPORT_READY",
            extras = mapOf(
                "heading" to (if (isRu) "Архив готов к скачиванию" else "Your data archive is ready"),
                "intro" to (if (isRu)
                    "Ваш экспорт персональных данных собран и готов к загрузке."
                else
                    "Your personal-data export has been compiled and is ready for download."),
                "downloadUrl" to downloadUrl,
                "expiresAt" to formatDateTime(expiresAt, locale),
                "fileSize" to fileSize,
                "ctaUrl" to downloadUrl,
                "ctaLabel" to (if (isRu) "Скачать архив" else "Download archive"),
            ),
        )
    }

    /**
     * Common pipeline: render template → wrap OutgoingEmail → ship through provider. Each
     * caller method customises only the `template` + `extras` map. Configuration set is
     * always UNTRACKED for this class — see file-level KDoc.
     */
    private fun send(
        template: String,
        to: String,
        locale: Locale,
        eventType: String,
        extras: Map<String, Any?>,
    ): DeliveryResult {
        val deliveryId = UUID.randomUUID()
        val unsubscribeUrl = "https://qleex.com/legal/email-types#$template"
        val isRu = locale.language == "ru"

        val baseModel: MutableMap<String, Any?> = mutableMapOf(
            "manageUrl" to unsubscribeUrl,
            "manageLabel" to (if (isRu) "Об этом письме" else "About this email"),
            "reasonForReceipt" to (if (isRu)
                "Это служебное письмо. Вы получили его, потому что у вас есть аккаунт на Qleex."
            else
                "This is a service message. You received it because you have a Qleex account."),
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        baseModel.putAll(extras)

        val email = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = template,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = baseModel,
            ),
        )

        return emailDeliveryService.send(
            OutgoingEmail(
                deliveryId = deliveryId,
                to = to,
                from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
                replyTo = postboxProperties.replyToAddress,
                subject = email.subject,
                htmlBody = email.htmlBody,
                plainBody = email.plainBody,
                headers = email.headers,
                tags = mapOf(
                    "template" to template,
                    "deliveryId" to deliveryId.toString(),
                    "eventType" to eventType,
                ),
                configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            ),
            eventType = eventType,
        )
    }

    private fun formatDateTime(instant: Instant, locale: Locale): String {
        val zone = ZoneId.of("Europe/Moscow")
        val dt = LocalDateTime.ofInstant(instant, zone)
        val pattern = if (locale.language == "en") "yyyy-MM-dd HH:mm 'MSK'" else "dd.MM.yyyy HH:mm 'МСК'"
        return dt.format(DateTimeFormatter.ofPattern(pattern, locale))
    }
}
