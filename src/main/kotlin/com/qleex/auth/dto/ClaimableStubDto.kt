package com.qleex.auth.dto

/**
 * Privacy-minimised preview of a claimable off-platform record, surfaced on the phone-OTP verify
 * response so the frontend can render the "Вы [имя]?" plate (T2.4).
 *
 * Returned ONLY to a caller who has just proven possession of the phone via OTP — i.e. it describes
 * *their own* footprint on the platform. Deliberately minimal: it reveals the first **name** the
 * master recorded (so the person can recognise themselves) and how many bookings would transfer, but
 * **never the master's identity, business, or the services** — at banner time the caller has not yet
 * confirmed they are the intended client, so naming the master could leak a third party's visit if the
 * number was mistyped. Full booking details surface only AFTER the user confirms and authenticates.
 * Mirrors the strict minimisation already in `ClientLookupService` / `ClientContactService`.
 */
data class ClaimableStubDto(
    /** First name the master typed when booking. Null when the walk-in was phone-only (no name). */
    val name: String?,
    /** Non-cancelled bookings that would move to the account on claim. ≥1 in practice (walk-in books one). */
    val bookingCount: Int,
)
