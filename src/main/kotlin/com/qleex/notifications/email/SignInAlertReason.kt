package com.qleex.notifications.email

/**
 * Why the new-device-login security email is firing. Decided by
 * [NewDeviceLoginNotifier], consumed by
 * [com.qleex.notifications.transport.LifecycleEmailService.sendNewDeviceLogin]
 * only for picking the heading/intro copy — the template itself
 * doesn't branch on this.
 *
 * Lives in the email package (not transport) because the decision
 * happens here: the notifier is the only call site that constructs
 * a value, the transport service just reads it. The natural import
 * direction is email → transport, not the other way round.
 * PR-37 review MED-3.
 */
enum class SignInAlertReason {
    /** First successful login on a previously-unseen device-id. */
    NEW_DEVICE,

    /** Same device, but geo not in the user's last-7-sign-in cluster (plan §9.5). */
    UNFAMILIAR_LOCATION,
}
