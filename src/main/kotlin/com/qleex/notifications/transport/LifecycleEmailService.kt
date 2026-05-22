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
 *    defeats the purpose. Note: `sendNewDeviceLogin` is invoked from the
 *    `@TransactionalEventListener(AFTER_COMMIT) @Async("auditExecutor")`
 *    listener inside [com.qleex.notifications.email.NewDeviceLoginNotifier] —
 *    "within seconds" applies to the SES round-trip, not the dispatch lag,
 *    which is bounded by the auditExecutor queue depth (typically <100ms).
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
    private val meterRegistry: io.micrometer.core.instrument.MeterRegistry,
    // ADR 0012 — see EmailTemplateRenderer for the default-value rationale.
    private val engineFlag: com.qleex.notifications.content.EmailEngineFlag =
        com.qleex.notifications.content.EmailEngineFlag(
            com.qleex.notifications.content.EmailEngineProperties(),
        ),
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

    /**
     * Security alert fired the moment a staff account hits the failed-login
     * threshold and gets temporarily locked. Plan §9.4. UNTRACKED config-set
     * (matches the rest of the security-class family) and direct-send because
     * a locked-out user needs to see the alert immediately — an outbox lag of
     * minutes defeats the purpose.
     *
     * Critically, [extras] carries no attempt-count or remaining-budget — that
     * would help an attacker calibrate the lockout policy. Only the unlock
     * time + a recovery CTA are surfaced.
     */
    fun sendAccountLocked(
        to: String,
        locale: Locale,
        lockedUntil: Instant,
        recoveryUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "account-locked",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_LOCKED",
            extras = mapOf(
                "heading" to (if (isRu) "Аккаунт временно заблокирован" else "Your account is temporarily locked"),
                "intro" to (if (isRu)
                    "Из-за нескольких неудачных попыток входа аккаунт временно заблокирован для защиты. После окончания периода вы сможете войти снова."
                else
                    "After several failed sign-in attempts, your account has been temporarily locked for protection. You will be able to sign in again after the period ends."),
                "lockedUntil" to formatDateTime(lockedUntil, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to (if (isRu) "Сбросить пароль" else "Reset password"),
            ),
        )
    }

    /**
     * §9.5: an `unfamiliar-location` variant joins the original
     * `new-device` trigger. Same template, different `heading` / `intro`
     * copy depending on the [reason] — the recipient sees a tailored
     * message that matches the actual signal, instead of a generic
     * "new device" alert that would confuse a user signing in from
     * the same device but a different city (VPN, travel, mobile
     * roaming). The [SignInAlertReason] enum lives in the email
     * package because the decision is made there (PR-37 review MED-3).
     */
    fun sendNewDeviceLogin(
        to: String,
        locale: Locale,
        deviceLabel: String,
        locationLabel: String,
        signInAt: Instant,
        recoveryUrl: String,
        reason: com.qleex.notifications.email.SignInAlertReason =
            com.qleex.notifications.email.SignInAlertReason.NEW_DEVICE,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val heading = when (reason) {
            com.qleex.notifications.email.SignInAlertReason.NEW_DEVICE ->
                if (isRu) "Новый вход в аккаунт" else "Sign-in from a new device"
            com.qleex.notifications.email.SignInAlertReason.UNFAMILIAR_LOCATION ->
                if (isRu) "Вход из незнакомого места" else "Sign-in from an unfamiliar location"
        }
        val intro = when (reason) {
            com.qleex.notifications.email.SignInAlertReason.NEW_DEVICE ->
                if (isRu) "В ваш Qleex только что вошли с нового устройства."
                else "Someone just signed in to your Qleex account from a new device."
            com.qleex.notifications.email.SignInAlertReason.UNFAMILIAR_LOCATION ->
                // LOW-1 fix: drop the "no action required" reassurance — it
                // contradicted the CTA below which says "Это был не я". The
                // user is supposed to scan the location and react; the new
                // wording invites that without softening the security tone.
                if (isRu) "В ваш Qleex вошли из места, где вы давно не были — проверьте, что это были вы."
                else "Someone signed in to your Qleex account from a location we haven't seen recently — please confirm it was you."
        }
        // LOW-1: NEW_DEVICE keeps the original "это был не я" reject CTA;
        // UNFAMILIAR_LOCATION uses a softer "review security" wording so
        // the higher false-positive rate doesn't burn user trust on real-
        // but-noisy events (VPN egress hops, mobile-carrier rotation,
        // travel). Both routes still land on /profile/security.
        val ctaLabel = when (reason) {
            com.qleex.notifications.email.SignInAlertReason.NEW_DEVICE ->
                if (isRu) "Это был не я" else "This wasn't me"
            com.qleex.notifications.email.SignInAlertReason.UNFAMILIAR_LOCATION ->
                if (isRu) "Проверить безопасность" else "Review security"
        }
        return send(
            template = "new-device-login",
            to = to,
            locale = locale,
            eventType = "NEW_DEVICE_LOGIN",
            extras = mapOf(
                "heading" to heading,
                "intro" to intro,
                "deviceLabel" to deviceLabel,
                "locationLabel" to locationLabel,
                "signInAt" to formatDateTime(signInAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to ctaLabel,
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
                "heading" to (if (isRu) "Рады видеть вас в Qleex!" else "Welcome to Qleex — we're glad you're here!"),
                "intro" to (if (isRu)
                    "Теперь все проверенные мастера индустрии красоты в одном месте. Найдите подходящего, посмотрите портфолио и забронируйте в один клик. Если что-то непонятно — мы всегда рядом. Удачи!"
                else
                    "All the verified beauty professionals are now in one place. Find the right one, browse their portfolio and book in one click. If anything is unclear — we're always here to help. Best of luck!"),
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
                "heading" to (if (isRu) "Ваш архив готов" else "Your archive is ready"),
                "intro" to (if (isRu)
                    "Мы собрали экспорт ваших персональных данных — он готов к загрузке. Архив будет доступен до указанной даты ниже. Если возникнут вопросы — мы рядом."
                else
                    "We've compiled your personal-data export and it's ready for download. The archive is available until the date below. If you have any questions — we're here to help."),
                "downloadUrl" to downloadUrl,
                "expiresAt" to formatDateTime(expiresAt, locale),
                "fileSize" to fileSize,
                "ctaUrl" to downloadUrl,
                "ctaLabel" to (if (isRu) "Скачать архив" else "Download archive"),
            ),
        )
    }

    // ── Orphan-event templates (PR-12 of email-system plan §3) ────────────────

    /**
     * Email leg for `GIFT_CARD_ACTIVATED`. Sent to the gift-card RECIPIENT
     * (buyer already saw payment-receipt). `personalMessage` is the buyer's
     * raw free-form note; HTML-escape + newline→<br> happens HERE so the
     * handler doesn't need to know about XSS protection. The plain text
     * companion (.txt) gets the un-escaped version. Pass null when the buyer
     * left no note. The non-account-holder disclosure ("someone bought you a
     * gift card") is auto-injected by EmailTemplateRenderer via the
     * GIFT_CARD_RECIPIENT PurposeCategory mapping (PR-32 §7.1; previously a
     * bespoke `reasonForReceipt` override here per PR-12 MED-3).
     */
    fun sendGiftCardActivated(
        to: String,
        locale: Locale,
        purchaserName: String?,
        masterContextLine: String,
        amountDisplay: String,
        code: String,
        expiresAtDisplay: String,
        personalMessage: String?,
        catalogUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        // XSS-defence — escape buyer-supplied free-form text before injecting
        // into the template's raw-render `[(${personalMessage})]`/`th:utext`
        // slot. Same shape as PR-9 aftercare. The plain-text variant skips
        // the <br> conversion (line breaks are native in plain text).
        val personalMessageHtml = personalMessage?.takeIf { it.isNotBlank() }
            ?.let { org.springframework.web.util.HtmlUtils.htmlEscape(it).replace("\n", "<br>") }
        val personalMessagePlain = personalMessage?.takeIf { it.isNotBlank() }
        return send(
            template = "gift-card-activated",
            to = to,
            locale = locale,
            eventType = "GIFT_CARD_ACTIVATED",
            extras = mapOf(
                "heading" to (if (isRu) "Вам подарили сертификат" else "A gift card just for you"),
                "intro" to (if (isRu)
                    "Это приятно — кто-то выбрал именно вас для этого подарка. Сертификат уже активирован, его можно потратить на любую процедуру в Qleex. С наилучшими пожеланиями!"
                else
                    "Someone special chose you for this gift. The gift card is activated and ready to use at checkout for any procedure on Qleex. With warmest wishes!"),
                "purchaserName" to purchaserName,
                "serviceContextLine" to masterContextLine,
                "amountDisplay" to amountDisplay,
                "code" to code,
                "expiresAt" to expiresAtDisplay,
                "personalMessage" to personalMessageHtml,
                "personalMessagePlain" to personalMessagePlain,
                "ctaUrl" to catalogUrl,
                "ctaLabel" to (if (isRu) "Выбрать мастера" else "Find a master"),
                // The category-correct "you got a gift card" disclosure is auto-injected
                // by EmailTemplateRenderer via the GIFT_CARD_RECIPIENT PurposeCategory
                // mapping (PR-32 §7.1).
            ),
        )
    }

    /**
     * Email leg for `WAITLIST_SLOT_AVAILABLE`. Time-sensitive — competes with
     * push + Telegram notifications fired by the same handler. Targets the
     * email-only cohort (no push consent, no Telegram link).
     */
    fun sendWaitlistSlotAvailable(
        to: String,
        locale: Locale,
        masterDisplayName: String,
        serviceName: String,
        desiredDateDisplay: String,
        slotPickerUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "waitlist-slot-available",
            to = to,
            locale = locale,
            eventType = "WAITLIST_SLOT_AVAILABLE",
            extras = mapOf(
                "heading" to (if (isRu) "Слот, который вы ждали — свободен" else "The slot you were waiting for is open"),
                "intro" to (if (isRu)
                    "Хорошие новости! Слот по вашему листу ожидания только что открылся. Откройте Qleex и забронируйте — первый, кто это сделает, заберёт его себе. Не упустите!"
                else
                    "Great news! A slot from your waitlist just opened up. Open Qleex and book it — first one to confirm takes the slot. Don't miss it!"),
                "masterDisplayName" to masterDisplayName,
                "serviceName" to serviceName,
                "desiredDate" to desiredDateDisplay,
                "ctaUrl" to slotPickerUrl,
                "ctaLabel" to (if (isRu) "Записаться" else "Book now"),
            ),
        )
    }

    // ── Email management flow (PR-3 of email-system plan) ─────────────────────

    /** OTP code email for first-time email attach. Direct-send (latency-critical). */
    fun sendEmailAddVerify(to: String, locale: Locale, code: String): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "email-add-verify",
            to = to,
            locale = locale,
            eventType = "EMAIL_ADD_VERIFY",
            extras = mapOf(
                "heading" to (if (isRu) "Подтвердите email" else "Verify your email"),
                "intro" to (if (isRu)
                    "Введите этот код в приложении, чтобы привязать email к аккаунту Qleex."
                else
                    "Enter this code in the app to attach this email to your Qleex account."),
                "code" to code,
                "ttlText" to (if (isRu) "Код действует 5 минут." else "The code is valid for 5 minutes."),
                "didNotRequest" to (if (isRu)
                    "Если вы не запрашивали привязку — проигнорируйте это письмо."
                else
                    "If you didn't request this attachment, ignore this email."),
            ),
        )
    }

    /** OTP code email for changing the verified email to a new address. */
    fun sendEmailChangeOtp(to: String, locale: Locale, code: String): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "email-change-verify",
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_VERIFY",
            extras = mapOf(
                "heading" to (if (isRu) "Подтвердите смену email" else "Verify the email change"),
                "intro" to (if (isRu)
                    "Введите этот код в приложении, чтобы завершить смену email на этот адрес."
                else
                    "Enter this code in the app to complete the email change to this address."),
                "code" to code,
                "ttlText" to (if (isRu) "Код действует 5 минут." else "The code is valid for 5 minutes."),
                "didNotRequest" to (if (isRu)
                    "Если вы не запрашивали смену — проигнорируйте это письмо."
                else
                    "If you didn't request this change, ignore this email."),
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
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "email-change-alert",
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_ALERT",
            extras = mapOf(
                "heading" to (if (isRu) "Изменён email на аккаунте" else "Account email was changed"),
                "intro" to (if (isRu)
                    "Кто-то изменил email на вашем аккаунте Qleex. Если это были вы — ничего делать не нужно."
                else
                    "Someone changed the email on your Qleex account. If this was you, no action is required."),
                "maskedNewEmail" to maskedNewEmail,
                "revertExpiresAt" to formatDateTime(revertExpiresAt, locale),
                "ctaUrl" to revertUrl,
                "ctaLabel" to (if (isRu) "Отменить смену" else "Cancel the change"),
                "revertHelp" to (if (isRu)
                    "Ссылка одноразовая и действует 24 часа. После этого срока email останется новым."
                else
                    "The link is single-use and valid for 24 hours. After that the email change becomes permanent."),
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
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "email-changed-confirmed",
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGED_CONFIRMED",
            extras = mapOf(
                "heading" to (if (isRu) "Email на аккаунте обновлён" else "Account email updated"),
                "intro" to (if (isRu)
                    "Готово — все следующие письма Qleex будут приходить на новый адрес. Если меняли email не вы, сразу напишите в поддержку."
                else
                    "All set — all future Qleex emails will be sent to the new address. If you didn't make this change, contact support right away."),
                "oldEmail" to oldEmail,
                "newEmail" to newEmail,
                "changedAt" to formatDateTime(changedAt, locale),
            ),
        )
    }

    /** Sent to BOTH addresses after a successful revert via the alert link. */
    fun sendEmailReverted(
        to: String,
        locale: Locale,
        restoredEmail: String,
        revertedAt: Instant,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "email-reverted",
            to = to,
            locale = locale,
            eventType = "EMAIL_REVERTED",
            extras = mapOf(
                "heading" to (if (isRu) "Смена email отменена" else "Email change reverted"),
                "intro" to (if (isRu)
                    "Email на вашем аккаунте Qleex остался прежним — письма продолжат приходить на этот адрес. Если не вы отменяли смену, свяжитесь с поддержкой."
                else
                    "The email on your Qleex account remains unchanged — emails will continue to arrive at this address. If you didn't request the revert, please contact support."),
                "restoredEmail" to restoredEmail,
                "revertedAt" to formatDateTime(revertedAt, locale),
            ),
        )
    }

    /**
     * Common pipeline: render template → wrap OutgoingEmail → ship through provider. Each
     * caller method customises only the `template` + `extras` map. Configuration set is
     * always UNTRACKED for this class — see file-level KDoc.
     *
     * Per-template observability:
     *  - **Send-status counter** is emitted ONCE in the system at the provider level
     *    (`YandexPostboxEmailProvider.recordMetric` → `notification.email.template
     *    {template,locale,role,status}`). It covers both lifecycle paths (this class)
     *    AND booking paths (`BookingEmailSmsNotificationHandler`) so dashboards built
     *    on that counter capture the full send surface. No duplicate emission here.
     *  - **Render-error counter** is genuinely new (PR-4). Emitted here because a
     *    render failure aborts BEFORE the provider call — the provider counter has
     *    no chance to fire. `email_render_error_total{template,reason}` surfaces a
     *    broken template in Grafana before users report missing emails.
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
            // `reasonForReceipt` is auto-injected by EmailTemplateRenderer from
            // footer.reason.<PurposeCategory.forTemplate(template).key> — PR-32 §7.1.
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        baseModel.putAll(extras)

        val email = try {
            renderer.render(
                EmailTemplateRenderer.RenderInput(
                    template = template,
                    locale = locale,
                    deliveryId = deliveryId,
                    unsubscribeUrl = unsubscribeUrl,
                    model = baseModel,
                ),
            )
        } catch (e: Exception) {
            // ADR 0012 — extended with `engine` + `locale` tags to support per-engine
            // failure-rate dashboards during the MJML → react-email migration soak window.
            // Existing dashboards filtering on only `template,reason` continue to work
            // (Micrometer / Prometheus tag-selection is additive).
            //
            // Cardinality guard: keep `reason = e.javaClass.simpleName` (NOT message).
            // Total bounded cardinality = 34 templates × 2 engines × 2 locales × ~5
            // exception classes ≈ 700 series. Switching to `e.message` would
            // unbound the dimension and blow Prometheus.
            meterRegistry.counter(
                "email.render.error",
                "template", template,
                "reason", e.javaClass.simpleName,
                "engine", engineFlag.resolve(template).name.lowercase(),
                "locale", locale.toLanguageTag(),
            ).increment()
            throw e
        }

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
