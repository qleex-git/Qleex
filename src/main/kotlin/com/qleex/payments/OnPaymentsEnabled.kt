package com.qleex.payments

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/**
 * Composed annotation: registers the bean only when `app.payments.enabled=true`.
 *
 * Apply on schedulers / providers / outbox consumers that **call the payment
 * provider** (T-Bank capture/void/poll/initiate) and must NOT execute while the
 * rail is off. Replaces hand-written `@Component` +
 * `@ConditionalOnProperty("app.payments.enabled", havingValue = "true")` pairs.
 *
 * Do NOT apply on pure-retention / state-cleanup beans (e.g. expiry of stored
 * intents, gift cards, packages). Those must run regardless of the flag so
 * legacy rows from a previous flag-ON window keep getting expired during a
 * flag-OFF period — otherwise stale data accumulates indefinitely.
 *
 * Note: this only gates payment-rail beans. Beans tied to the master-payouts
 * rail use `app.payouts.enabled` and stay on a separate annotation.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Component
@ConditionalOnProperty("app.payments.enabled", havingValue = "true")
annotation class OnPaymentsEnabled
