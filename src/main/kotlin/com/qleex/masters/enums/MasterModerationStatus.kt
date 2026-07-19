package com.qleex.masters.enums

/**
 * Moderation status for a whole master PROFILE (distinct from [ModerationStatus],
 * which gates individual portfolio photos).
 *
 * A profile must be APPROVED to appear on any public read path. With
 * `app.masters.moderation.enabled` ON, a created profile starts in [DRAFT] (off
 * the queue, not public) and only enters [PENDING] once it's go-live-ready — so
 * an admin reviews a substantive profile, never an empty one. Flag OFF →
 * [APPROVED] on create (legacy auto-publish). The V25 migration defaults existing
 * rows to APPROVED so no live master is hidden on rollout; V67 adds DRAFT.
 *
 * State machine (enforced in MasterProfileService + AdminMasterModerationService):
 *   create (flag ON)         -> DRAFT      (off the queue, not public)
 *   DRAFT   required complete -> PENDING   (auto-submit: active services + schedule + address)
 *   PENDING  approve          -> APPROVED  (public)
 *   PENDING  reject           -> REJECTED  (category + note shown to master)
 *   REJECTED edit+save        -> PENDING   (auto-resubmit)
 *   any      block            -> BLOCKED   (cancels future bookings; reversible via unblock)
 *   BLOCKED  unblock          -> APPROVED  (cancelled bookings are NOT restored)
 *   APPROVED pause            -> PAUSED    (soft hide: reason shown to master, existing
 *                                           bookings SURVIVE, no new bookings accepted)
 *   PAUSED   unpause          -> APPROVED  (back in the feed)
 *
 * [PAUSED] is the softer sibling of [BLOCKED]: both hide the master from every public
 * surface (only APPROVED is visible), but PAUSED does NOT cancel existing bookings and is
 * meant for a temporary, benign hide with a reason visible to the master. Added by V72.
 */
enum class MasterModerationStatus {
    DRAFT,
    PENDING,
    APPROVED,
    REJECTED,
    BLOCKED,
    PAUSED,
}
