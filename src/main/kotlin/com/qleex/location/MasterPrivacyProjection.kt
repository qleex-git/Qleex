package com.qleex.location

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.PrecisionLevel
import kotlin.math.roundToInt

/**
 * Privacy-safe read-side projection for public-facing master surfaces.
 *
 * Russian-market context: a private ("INDIVIDUAL") master usually works
 * from a home studio and should not leak their exact home address on the
 * public catalog or profile page. They opt into GENERALIZED by default
 * (see V14 backfill). Anyone who is not the owner or staff (i.e. the
 * rest of the internet) must see:
 *
 *   * snapped coordinates (~300m grid, 3 decimal places)
 *   * no street address — replaced with `landmark` ("Рядом с м. Тверская")
 *     or the city fallback
 *   * no `accessNotes` (entrance, floor, intercom, parking, comment)
 *
 * The exact address is released only through the `BookingDetail` gate
 * once the master confirms the appointment.
 *
 * Salons (`precisionLevel = EXACT`) are businesses — their address is
 * always public, so `apply` is a no-op for them.
 *
 * All masking happens here. Controllers never touch entity fields
 * directly; they call [maskedProjection] and pass the result into the DTO
 * builders. A forgotten call fails the `MasterProfilePublicProjectionTest`
 * contract test in CI, so the leak surface stays bounded to this file.
 */
object MasterPrivacyProjection {

    /** 3-decimal grid (~110m latitude / 70m longitude at Moscow) — OWASP-friendly. */
    private const val GRID_DECIMALS = 3

    /**
     * Compute the viewer-safe projection of a master's location.
     *
     * @param profile the entity read from DB.
     * @param viewerUserId id of the caller, or null for anonymous.
     * @param landmarkFallback server-side landmark resolver (optional — only
     *   used when the profile's own `landmark` field is blank).
     * @return the tuple of (address, shortAddress, lat, lng, accessNotes)
     *   that is safe to serialise to the public.
     */
    fun maskedProjection(
        profile: MasterProfile,
        viewerUserId: java.util.UUID?,
        landmarkFallback: ((Double, Double) -> String?)? = null,
    ): MasterLocationView {
        val viewerIsOwner = viewerUserId != null && viewerUserId == profile.user.id
        val shouldMask = !viewerIsOwner && profile.precisionLevel == PrecisionLevel.GENERALIZED

        if (!shouldMask) {
            return MasterLocationView(
                address = profile.address,
                shortAddress = profile.shortAddress,
                latitude = profile.latitude,
                longitude = profile.longitude,
                landmark = profile.landmark,
                accessNotes = profile.accessNotes,
                precisionLevel = profile.precisionLevel,
                isMasked = false,
            )
        }

        val lat = profile.latitude
        val lng = profile.longitude
        val snappedLat = lat?.let(::snap)
        val snappedLng = lng?.let(::snap)

        // Prefer stored landmark; fall back to LandmarkService lookup.
        val landmark = profile.landmark?.takeIf { it.isNotBlank() }
            ?: if (lat != null && lng != null && landmarkFallback != null) {
                landmarkFallback(lat, lng)
            } else {
                null
            }

        return MasterLocationView(
            // Address hidden: replaced with landmark or city fallback so the
            // public LocationCard never renders an empty string.
            address = null,
            shortAddress = landmark ?: profile.city,
            latitude = snappedLat,
            longitude = snappedLng,
            landmark = landmark,
            // Access notes are the most sensitive part — intercom codes and
            // entrance details only reach a client after they book a visit.
            accessNotes = null,
            precisionLevel = profile.precisionLevel,
            isMasked = true,
        )
    }

    /**
     * Snap a coordinate to the 3-decimal grid. Always rounds (not floors)
     * so clients near the grid boundary don't consistently skew the pin
     * in one direction.
     */
    fun snap(value: Double): Double {
        val factor = Math.pow(10.0, GRID_DECIMALS.toDouble())
        return (value * factor).roundToInt() / factor
    }
}

/**
 * Read-side envelope for the subset of master-profile fields that
 * MasterPrivacyProjection may rewrite. Used as an override when building
 * DTOs — entity fields stay untouched.
 */
data class MasterLocationView(
    val address: String?,
    val shortAddress: String?,
    val latitude: Double?,
    val longitude: Double?,
    val landmark: String?,
    val accessNotes: Map<String, Any?>?,
    val precisionLevel: PrecisionLevel,
    val isMasked: Boolean,
)
