package com.qleex.masters.enums

/**
 * Moderation status for a whole master PROFILE (distinct from [ModerationStatus],
 * which gates individual portfolio photos).
 *
 * A profile must be APPROVED to appear on any public read path. Created profiles
 * enter [PENDING] when `app.masters.moderation.enabled` is ON (else [APPROVED],
 * the legacy auto-publish behaviour). The V23 migration defaults existing rows
 * to APPROVED so no live master is hidden on rollout.
 *
 * State machine (enforced in MasterProfileService + AdminMasterModerationService):
 *   create (flag ON)   -> PENDING
 *   PENDING  approve    -> APPROVED   (public)
 *   PENDING  reject     -> REJECTED   (category + note shown to master)
 *   REJECTED edit+save  -> PENDING    (auto-resubmit)
 *   any      block      -> BLOCKED    (cancels future bookings; reversible via unblock)
 *   BLOCKED  unblock     -> APPROVED   (cancelled bookings are NOT restored)
 */
enum class MasterModerationStatus {
    PENDING,
    APPROVED,
    REJECTED,
    BLOCKED,
}
