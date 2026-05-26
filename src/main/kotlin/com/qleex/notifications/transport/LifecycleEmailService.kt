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
     * Exhaustive routing helper: pick `<base>-admin` / `<base>-support` /
     * `<base>` from a nullable [com.qleex.auth.StaffAudience]. The `when`
     * over `null + each enum value` is compiler-checked exhaustive — adding
     * a future `StaffAudience.FINANCE` will fail compilation at this single
     * site instead of silently routing through the previous `else -> base`
     * branch (which sent admin/support emails to the client template).
     */
    private fun templateFor(base: String, audience: com.qleex.auth.StaffAudience?): String =
        when (audience) {
            com.qleex.auth.StaffAudience.ADMIN -> "$base-admin"
            com.qleex.auth.StaffAudience.SUPPORT -> "$base-support"
            null -> base
        }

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
        // 2026-05-22 Phase C+: routes admin recipients to the admin variant
        // (LayoutAdminV2, utility-tone copy). Default null = client/master.
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("password-changed", audience),
            to = to,
            locale = locale,
            eventType = "PASSWORD_CHANGED",
            extras = mapOf(
                // heading + intro live in i18n (passwordChanged.heading; template has no <Var intro>).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("account-locked", audience),
            to = to,
            locale = locale,
            eventType = "ACCOUNT_LOCKED",
            extras = mapOf(
                // heading + intro live in i18n (accountLocked.heading / .intro).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        // heading lives in i18n (newDeviceLogin.heading.{newDevice,unfamiliarLocation}).
        // The template branches via <Show when="isUnfamiliarLocation">. The intro Var
        // was previously set but never displayed (template has no <Var intro> slot —
        // the device-table conveys the message). isUnfamiliarLocation flag drives the
        // heading variant.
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
            template = templateFor("new-device-login", audience),
            to = to,
            locale = locale,
            eventType = "NEW_DEVICE_LOGIN",
            extras = mapOf(
                "isUnfamiliarLocation" to
                    (reason == com.qleex.notifications.email.SignInAlertReason.UNFAMILIAR_LOCATION),
                "deviceLabel" to deviceLabel,
                "locationLabel" to locationLabel,
                "signInAt" to formatDateTime(signInAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to ctaLabel,
            ),
        )
    }

    /**
     * Stage 4 — alert email when a new OAuth/Telegram identity is connected
     * to the user's account. Pairs with the SMS variant for phone-only users
     * (sent by [com.qleex.auth.identity.IdentityManagementService] via
     * [com.qleex.auth.sender.SmsSender] when no verified email is available).
     *
     * Uses the existing `new-device-login` template — same shape ("security-
     * relevant event happened on your account, here's a CTA"). A dedicated
     * `identity-connected` MJML template can be added later if the wording
     * needs to diverge; the audit row already carries the precise event type.
     *
     * UNTRACKED config set (security alerts must not load tracking pixels —
     * see [send] for the config-set selection).
     */
    fun sendIdentityConnected(
        to: String,
        locale: Locale,
        providerLabel: String,
        connectedAt: Instant,
        recoveryUrl: String,
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("new-device-login", audience),
            to = to,
            locale = locale,
            eventType = "IDENTITY_CONNECTED",
            extras = mapOf(
                "isUnfamiliarLocation" to false,
                "deviceLabel" to if (isRu) "Новый способ входа: $providerLabel" else "New sign-in method: $providerLabel",
                "locationLabel" to "",
                "signInAt" to formatDateTime(connectedAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to if (isRu) "Это был не я" else "This wasn't me",
            ),
        )
    }

    /**
     * Stage 4 review S-H2 — alert email when an identity is DISCONNECTED
     * from the user's account. Removing a login vector narrows recovery
     * options and is at least as high-signal as adding one. Pairs with
     * [sendIdentityConnected]; both share the `new-device-login` template
     * for now (dedicated MJML can come later).
     *
     * Phone-only fallback handled at the controller (mirror of connect path
     * via SmsSender).
     */
    fun sendIdentityDisconnected(
        to: String,
        locale: Locale,
        providerLabel: String,
        disconnectedAt: Instant,
        recoveryUrl: String,
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("new-device-login", audience),
            to = to,
            locale = locale,
            eventType = "IDENTITY_DISCONNECTED",
            extras = mapOf(
                "isUnfamiliarLocation" to false,
                "deviceLabel" to if (isRu) "Отключён способ входа: $providerLabel" else "Sign-in method removed: $providerLabel",
                "locationLabel" to "",
                "signInAt" to formatDateTime(disconnectedAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to if (isRu) "Это был не я" else "This wasn't me",
            ),
        )
    }

    fun sendWelcome(
        to: String,
        locale: Locale,
        userDisplayName: String,
        catalogUrl: String,
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = if (audience == com.qleex.auth.StaffAudience.ADMIN) "account-welcome-admin" else "account-welcome",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_WELCOME",
            extras = mapOf(
                // heading + intro live in i18n (accountWelcome.heading / .intro).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = if (audience == com.qleex.auth.StaffAudience.ADMIN) "account-deletion-confirmed-admin" else "account-deletion-confirmed",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_DELETED",
            extras = mapOf(
                // heading + intro live in i18n (accountDeletionConfirmed.heading / .intro).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = if (audience == com.qleex.auth.StaffAudience.ADMIN) "data-export-ready-admin" else "data-export-ready",
            to = to,
            locale = locale,
            eventType = "DATA_EXPORT_READY",
            extras = mapOf(
                // heading + intro live in i18n (dataExportReady.heading / .intro).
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
                // heading + intro live in i18n (giftCardActivated.heading / .intro).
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
                // heading + intro live in i18n (waitlistSlotAvailable.heading / .intro).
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
    fun sendEmailAddVerify(to: String, locale: Locale, code: String, audience: com.qleex.auth.StaffAudience? = null): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("email-add-verify", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_ADD_VERIFY",
            extras = mapOf(
                // heading + intro live in i18n (emailAddVerify.heading / .intro).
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
    fun sendEmailChangeOtp(to: String, locale: Locale, code: String, audience: com.qleex.auth.StaffAudience? = null): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("email-change-verify", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_VERIFY",
            extras = mapOf(
                // heading + intro live in i18n (emailChangeVerify.heading; template has no <Var intro>).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("email-change-alert", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGE_ALERT",
            extras = mapOf(
                // heading + intro live in i18n (emailChangeAlert.heading; template has no <Var intro>).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("email-changed-confirmed", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_CHANGED_CONFIRMED",
            extras = mapOf(
                // heading + intro live in i18n (emailChangedConfirmed.heading / .intro).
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
        audience: com.qleex.auth.StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = templateFor("email-reverted", audience),
            to = to,
            locale = locale,
            eventType = "EMAIL_REVERTED",
            extras = mapOf(
                // heading + intro live in i18n (emailReverted.heading / .intro).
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

    // ─── Admin-unique workflow emails (Phase C+ part 3, 2026-05-22) ─────
    // Templates + transport wired. CALLER integration follows per workflow:
    //   sendAuditExportReady        → AdminController.exportAudit (async)
    //   sendSalonExportReady        → AdminSalonExportController (async)
    //   sendModerationQueuePending  → new scheduled digest job
    //   sendSecurityIncident        → EmailSuppressionGrowthGauge alarm /
    //                                 audit-chain integrity break / etc.
    //   sendAdminRoleGranted        → AdminUserCommandService role grant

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
        return send(
            template = "audit-export-ready-admin",
            to = to,
            locale = locale,
            eventType = "AUDIT_EXPORT_READY_ADMIN",
            extras = mapOf(
                "dateRange" to dateRange,
                "rowCount" to rowCount.toString(),
                "fileSize" to fileSize,
                "downloadUrl" to downloadUrl,
                "expiresAt" to formatDateTime(expiresAt, locale),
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
        return send(
            template = "salon-export-ready-admin",
            to = to,
            locale = locale,
            eventType = "SALON_EXPORT_READY_ADMIN",
            extras = mapOf(
                "salonCount" to salonCount.toString(),
                "fileSize" to fileSize,
                "downloadUrl" to downloadUrl,
                "expiresAt" to formatDateTime(expiresAt, locale),
                "ctaLabel" to (if (isRu) "Скачать CSV" else "Download CSV"),
            ),
        )
    }

    fun sendModerationQueuePending(
        to: String,
        locale: Locale,
        portfolioCount: Long,
        reviewCount: Long,
        masterCount: Long,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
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

    fun sendSecurityIncident(
        to: String,
        locale: Locale,
        incidentType: String,
        severity: String,
        detectedAt: Instant,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "security-incident-admin",
            to = to,
            locale = locale,
            eventType = "SECURITY_INCIDENT_ADMIN",
            extras = mapOf(
                "incidentType" to incidentType,
                "severity" to severity,
                "detectedAt" to formatDateTime(detectedAt, locale),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Посмотреть инцидент" else "Review incident"),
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
        return send(
            template = "admin-role-granted-admin",
            to = to,
            locale = locale,
            eventType = "ADMIN_ROLE_GRANTED_ADMIN",
            extras = mapOf(
                "grantedRole" to grantedRole,
                "grantedBy" to grantedBy,
                "grantedAt" to formatDateTime(grantedAt, locale),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть админ-панель" else "Open admin panel"),
            ),
        )
    }

    // ─── Phase C+ part 4: caller-integration sweep methods ─────────────

    fun sendCampaignReviewApproved(
        to: String,
        locale: Locale,
        campaignTitle: String,
        approverName: String,
        approvedAt: Instant,
        reviewNotes: String?,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val extras = mutableMapOf<String, Any?>(
            "campaignTitle" to campaignTitle,
            "approverName" to approverName,
            "approvedAt" to formatDateTime(approvedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Открыть кампанию" else "Open campaign"),
        )
        if (!reviewNotes.isNullOrBlank()) extras["reviewNotes"] = reviewNotes
        return send(
            template = "campaign-review-approved-admin",
            to = to,
            locale = locale,
            eventType = "CAMPAIGN_REVIEW_APPROVED_ADMIN",
            extras = extras,
        )
    }

    fun sendCampaignReviewRejected(
        to: String,
        locale: Locale,
        campaignTitle: String,
        reviewerName: String,
        reviewedAt: Instant,
        reviewNotes: String?,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val extras = mutableMapOf<String, Any?>(
            "campaignTitle" to campaignTitle,
            "reviewerName" to reviewerName,
            "reviewedAt" to formatDateTime(reviewedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Доработать" else "Edit campaign"),
        )
        if (!reviewNotes.isNullOrBlank()) extras["reviewNotes"] = reviewNotes
        return send(
            template = "campaign-review-rejected-admin",
            to = to,
            locale = locale,
            eventType = "CAMPAIGN_REVIEW_REJECTED_ADMIN",
            extras = extras,
        )
    }

    fun sendPayoutSettingsVerified(
        to: String,
        locale: Locale,
        verifiedAt: Instant,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "payout-settings-verified-master",
            to = to,
            locale = locale,
            eventType = "PAYOUT_SETTINGS_VERIFIED_MASTER",
            extras = mapOf(
                "verifiedAt" to formatDateTime(verifiedAt, locale),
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
            "rejectedAt" to formatDateTime(rejectedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Обновить реквизиты" else "Update details"),
        )
        if (!rejectReason.isNullOrBlank()) extras["rejectReason"] = rejectReason
        return send(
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
        return send(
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

    // ─── Phase D: unique support workflow emails ────────────────────────

    fun sendTicketAssigned(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        ticketCategory: String,
        ticketSeverity: String,
        assignedBy: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "ticket-assigned-support",
            to = to,
            locale = locale,
            eventType = "TICKET_ASSIGNED_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "ticketCategory" to ticketCategory,
                "ticketSeverity" to ticketSeverity,
                "assignedBy" to assignedBy,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть тикет" else "Open ticket"),
            ),
        )
    }

    fun sendTicketNewUrgent(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        ticketCategory: String,
        ticketSeverity: String,
        customerName: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "ticket-new-urgent-support",
            to = to,
            locale = locale,
            eventType = "TICKET_NEW_URGENT_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "ticketCategory" to ticketCategory,
                "ticketSeverity" to ticketSeverity,
                "customerName" to customerName,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть срочный тикет" else "Open urgent ticket"),
            ),
        )
    }

    fun sendTicketCustomerReplied(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        customerName: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "ticket-customer-replied-support",
            to = to,
            locale = locale,
            eventType = "TICKET_CUSTOMER_REPLIED_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "customerName" to customerName,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть ответ" else "Read reply"),
            ),
        )
    }

    fun sendRefundFailed(
        to: String,
        locale: Locale,
        paymentId: String,
        customerName: String,
        amount: String,
        providerError: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "refund-failed-support",
            to = to,
            locale = locale,
            eventType = "REFUND_FAILED_SUPPORT",
            extras = mapOf(
                "paymentId" to paymentId,
                "customerName" to customerName,
                "amount" to amount,
                "providerError" to providerError,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть платёж" else "Open payment"),
            ),
        )
    }

    fun sendTicketQueueDigest(
        to: String,
        locale: Locale,
        openCount: Long,
        urgentCount: Long,
        slaRiskCount: Long,
        unassignedCount: Long,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return send(
            template = "ticket-queue-digest-support",
            to = to,
            locale = locale,
            eventType = "TICKET_QUEUE_DIGEST_SUPPORT",
            extras = mapOf(
                "openCount" to openCount.toString(),
                "urgentCount" to urgentCount.toString(),
                "slaRiskCount" to slaRiskCount.toString(),
                "unassignedCount" to unassignedCount.toString(),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть очередь" else "Open queue"),
            ),
        )
    }
}
