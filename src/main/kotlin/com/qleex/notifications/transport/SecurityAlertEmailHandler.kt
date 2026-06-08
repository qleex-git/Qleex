package com.qleex.notifications.transport

import com.qleex.auth.StaffAudience
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.email.SignInAlertReason
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.2 — extracted from LifecycleEmailService 960-LoC monolith.
 *
 * Owns the security-class alert family — every email a user should see
 * within seconds of a sensitive event on their account. All methods
 * route through [EmailSendPipeline] with the TRANSACTIONAL_UNTRACKED
 * configuration set (no tracking pixels on a "password changed" mail,
 * regardless of ANALYTICS consent).
 *
 * Methods covered: password-changed, account-locked, new-device-login,
 * identity-connected, identity-disconnected, account-deleted,
 * security-incident.
 *
 * The Welcome + DataExport + GiftCard + Ticketing groups stay in
 * LifecycleEmailService (separate domains, separate later cuts).
 */
@Component
class SecurityAlertEmailHandler(private val pipeline: EmailSendPipeline) {

    /**
     * [to] is the recipient email. The user's preferred [locale] drives both
     * subject and body translation; the per-template `intro` / `recoveryWindowText`
     * strings carry the RU/EN copy hard-coded here because they're security-
     * sensitive (mistranslation could confuse a panicked user) and rare enough
     * not to justify a separate i18n bundle layer.
     */
    fun sendPasswordChanged(
        to: String,
        locale: Locale,
        changedAt: Instant,
        requesterContext: String,
        recoveryUrl: String,
        // 2026-05-22 Phase C+: routes admin recipients to the admin variant
        // (LayoutAdminV2, utility-tone copy). Default null = client/master.
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("password-changed", audience),
            to = to,
            locale = locale,
            eventType = "PASSWORD_CHANGED",
            extras = mapOf(
                "changedAt" to pipeline.formatDateTime(changedAt, locale),
                "requesterContext" to requesterContext,
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to (if (isRu) "Это был не я" else "This wasn't me"),
            ),
        )
    }

    /**
     * Security alert fired the moment a staff account hits the failed-login
     * threshold and gets temporarily locked. Plan §9.4. UNTRACKED config-set
     * and direct-send because a locked-out user needs to see the alert
     * immediately — an outbox lag of minutes defeats the purpose.
     *
     * Critically, [extras] carries no attempt-count or remaining-budget —
     * that would help an attacker calibrate the lockout policy. Only the
     * unlock time + a recovery CTA are surfaced.
     */
    fun sendAccountLocked(
        to: String,
        locale: Locale,
        lockedUntil: Instant,
        recoveryUrl: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("account-locked", audience),
            to = to,
            locale = locale,
            eventType = "ACCOUNT_LOCKED",
            extras = mapOf(
                "lockedUntil" to pipeline.formatDateTime(lockedUntil, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to (if (isRu) "Сбросить пароль" else "Reset password"),
            ),
        )
    }

    /**
     * §9.5: an `unfamiliar-location` variant joins the original `new-device`
     * trigger. Same template, different `heading` / `intro` copy depending on
     * the [reason] — the recipient sees a tailored message matching the
     * actual signal, instead of a generic "new device" alert that would
     * confuse a user signing in from the same device but a different city
     * (VPN, travel, mobile roaming).
     */
    fun sendNewDeviceLogin(
        to: String,
        locale: Locale,
        deviceLabel: String,
        locationLabel: String,
        signInAt: Instant,
        recoveryUrl: String,
        reason: SignInAlertReason = SignInAlertReason.NEW_DEVICE,
        audience: StaffAudience? = null,
        master: Boolean = false,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val ctaLabel = when (reason) {
            SignInAlertReason.NEW_DEVICE ->
                if (isRu) "Это был не я" else "This wasn't me"
            SignInAlertReason.UNFAMILIAR_LOCATION ->
                if (isRu) "Проверить безопасность" else "Review security"
        }
        // master (user.role == MASTER) → brand-distinct master variant; staff →
        // audience variant; otherwise the client new-device-login.
        val template = if (master) "new-device-login-master" else pipeline.templateFor("new-device-login", audience)
        return pipeline.send(
            template = template,
            to = to,
            locale = locale,
            eventType = "NEW_DEVICE_LOGIN",
            extras = mapOf(
                "isUnfamiliarLocation" to (reason == SignInAlertReason.UNFAMILIAR_LOCATION),
                "deviceLabel" to deviceLabel,
                "locationLabel" to locationLabel,
                "signInAt" to pipeline.formatDateTime(signInAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to ctaLabel,
            ),
        )
    }

    /**
     * Stage 4 — alert email when a new OAuth/Telegram identity is connected
     * to the user's account. Reuses the new-device-login template (same
     * "security-relevant event happened on your account" shape); a dedicated
     * identity-connected MJML template can be added later if wording diverges.
     */
    fun sendIdentityConnected(
        to: String,
        locale: Locale,
        providerLabel: String,
        connectedAt: Instant,
        recoveryUrl: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("new-device-login", audience),
            to = to,
            locale = locale,
            eventType = "IDENTITY_CONNECTED",
            extras = mapOf(
                "isUnfamiliarLocation" to false,
                "deviceLabel" to if (isRu) "Новый способ входа: $providerLabel" else "New sign-in method: $providerLabel",
                "locationLabel" to "",
                "signInAt" to pipeline.formatDateTime(connectedAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to if (isRu) "Это был не я" else "This wasn't me",
            ),
        )
    }

    /**
     * Stage 4 review S-H2 — alert email when an identity is DISCONNECTED.
     * Removing a login vector narrows recovery options and is at least as
     * high-signal as adding one. Shares the new-device-login template with
     * the connect path (dedicated MJML can come later).
     */
    fun sendIdentityDisconnected(
        to: String,
        locale: Locale,
        providerLabel: String,
        disconnectedAt: Instant,
        recoveryUrl: String,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = pipeline.templateFor("new-device-login", audience),
            to = to,
            locale = locale,
            eventType = "IDENTITY_DISCONNECTED",
            extras = mapOf(
                "isUnfamiliarLocation" to false,
                "deviceLabel" to if (isRu) "Отключён способ входа: $providerLabel" else "Sign-in method removed: $providerLabel",
                "locationLabel" to "",
                "signInAt" to pipeline.formatDateTime(disconnectedAt, locale),
                "ctaUrl" to recoveryUrl,
                "ctaLabel" to if (isRu) "Это был не я" else "This wasn't me",
            ),
        )
    }

    fun sendAccountDeleted(
        to: String,
        locale: Locale,
        requestedAt: Instant,
        deletedAt: Instant,
        audience: StaffAudience? = null,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = if (audience == StaffAudience.ADMIN) "account-deletion-confirmed-admin" else "account-deletion-confirmed",
            to = to,
            locale = locale,
            eventType = "ACCOUNT_DELETED",
            extras = mapOf(
                "requestedAt" to pipeline.formatDateTime(requestedAt, locale),
                "deletedAt" to pipeline.formatDateTime(deletedAt, locale),
                "recoveryWindowText" to (
                    if (isRu)
                        "Восстановление аккаунта больше невозможно. Если вы захотите вернуться — потребуется создать новый."
                    else
                        "Account recovery is no longer possible. If you wish to return, you'll need to create a new account."
                ),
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
        return pipeline.send(
            template = "security-incident-admin",
            to = to,
            locale = locale,
            eventType = "SECURITY_INCIDENT_ADMIN",
            extras = mapOf(
                "incidentType" to incidentType,
                "severity" to severity,
                "detectedAt" to pipeline.formatDateTime(detectedAt, locale),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Посмотреть инцидент" else "Review incident"),
            ),
        )
    }
}
