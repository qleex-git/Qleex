package com.qleex.location

/**
 * Shared validator for the address / lat / lng / accessNotes triplet that
 * repeats across three entities (master profile, salon, user saved address).
 *
 * Kept as a pure utility (no dependencies) so it can be called from any
 * @Transactional service without stealing their autowire slots. Throws
 * `IllegalArgumentException` on violation — upstream controllers map this
 * to a 400 via `GlobalExceptionHandler.handleIllegalArgumentException`.
 *
 * Invariants enforced:
 *   * coordinates must be a pair (both null or both non-null)
 *   * latitude  ∈ [-90, 90]
 *   * longitude ∈ [-180, 180]
 *   * when coordinates are present, `address` must be non-blank
 *   * each `accessNotes` value ≤ 200 characters (after `toString`)
 *   * `confidence` (when present) ∈ [0, 1]
 */
object GeoFieldValidator {

    fun validate(
        address: String?,
        latitude: Double?,
        longitude: Double?,
        accessNotes: Map<String, Any?>? = null,
        confidence: Double? = null,
        requireAddressWhenCoordsPresent: Boolean = true,
    ) {
        val hasLat = latitude != null
        val hasLng = longitude != null
        require(hasLat == hasLng) { "latitude и longitude должны быть оба заданы или оба null" }

        if (latitude != null) {
            // Smart-cast: the `hasLat == hasLng` precondition guarantees longitude is non-null
            // here. Project coding-style forbids `!!`, so name the safe value explicitly.
            val lng = requireNotNull(longitude) { "longitude должна быть задана, если задана latitude" }
            require(latitude in -90.0..90.0) { "latitude должна быть от -90 до 90" }
            require(lng in -180.0..180.0) { "longitude должна быть от -180 до 180" }
            if (requireAddressWhenCoordsPresent) {
                require(!address.isNullOrBlank()) { "address обязателен, если указаны координаты" }
            }
        }

        confidence?.let {
            require(it in 0.0..1.0) { "confidence должна быть от 0 до 1" }
        }

        accessNotes?.forEach { (key, value) ->
            val rendered = value?.toString().orEmpty()
            require(rendered.length <= 200) {
                "accessNotes.$key слишком длинное (макс. 200 символов)"
            }
        }
    }
}
