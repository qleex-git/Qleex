package com.qleex.clientnotes

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * T2.4 — registration-time STUB claim ("Вы [имя]?").
 *
 * When **enabled**, the off-platform booking flow changes shape so a walk-in client can later claim
 * their own history on signup, the way top booking platforms (Fresha / Booking) do:
 *
 *  1. A master walk-in by PHONE for a number that is NOT yet a registered Qleex user creates a
 *     **phone-bearing STUB** (`contact_kind=STUB`, `stub_phone_e164=+7…`, no auth identity) instead
 *     of silently pre-creating an auto-login account. See [com.qleex.bookings.WalkInBookingService].
 *  2. When the real owner of that number registers (phone-OTP), the verify response carries a
 *     [com.qleex.auth.dto.ClaimableStubDto] preview so the frontend can show the "Вы [имя]?" plate.
 *  3. On "Да", `/auth/registration/complete` merges every matching stub into the fresh account
 *     ([StubClaimService.claimByPhone]); on "Нет", nothing transfers and the master keeps their record.
 *
 * Default **OFF**: until flipped, the walk-in PHONE path keeps its legacy auto-promote behaviour
 * (find-or-create a real PHONE identity that the later login reuses transparently — no banner), so
 * this is a fully reversible, zero-schema-change rollout. Auto-registered via
 * `@ConfigurationPropertiesScan` on Application.kt. Mirrored on the frontend by
 * `NEXT_PUBLIC_STUB_CLAIM_ENABLED` — the two MUST be turned on together (a phone-stub whose owner's
 * frontend can't claim it would never surface to that user).
 */
@ConfigurationProperties(prefix = "app.clients.stub-claim")
data class StubClaimProperties(
    val enabled: Boolean = false,
)
