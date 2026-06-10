package com.qleex.masters.enums

/**
 * Whether a master's saved work address is trusted (geocoded) or still needs a
 * human to eyeball it.
 *
 * Set automatically on every profile save (see
 * [com.qleex.masters.MasterProfileService.deriveAddressVerification]):
 *  - `VERIFIED` — a DaData/geocoder-sourced address with real coordinates and
 *    EXACT/GENERALIZED precision (also the empty/no-address default — nothing to
 *    review).
 *  - `NEEDS_VERIFICATION` — a hand-typed (`GeoSource.MANUAL`) address, an address
 *    with no coordinates, or one with `PrecisionLevel.AREA`/`NONE`. These surface
 *    in the admin address-verification queue, mirroring the portfolio-photo
 *    [ModerationStatus] pattern. Admins resolve them via
 *    `PATCH /api/v1/admin/masters/{id}/address/verify` (approve / snap-to-coords).
 */
enum class AddressVerificationStatus {
    VERIFIED,
    NEEDS_VERIFICATION,
}
