package com.qleex.admin

import com.qleex.admin.dto.LocationQualityKind
import com.qleex.admin.dto.LocationQualityPageDto
import com.qleex.common.response.ApiResponse
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Staff-only dashboard for spotting master / salon profiles with weak
 * location data. Populates a Yandex/2GIS-ready listing queue + surfaces
 * actionable suggestions so support can chat with the owner.
 *
 * Security: `STAFF` authority. The path-based rule in SecurityConfig for
 * /api/v1/admin also enforces STAFF, so the annotation here is for
 * documentation and belt-and-suspenders.
 */
@RestController
@RequestMapping("/api/v1/admin/location-quality")
@PreAuthorize("hasAuthority('STAFF')")
class AdminLocationQualityController(
    private val service: AdminLocationQualityService,
) {
    /**
     * Returns profiles scored below [threshold] (default 60) sorted by
     * score ascending (worst first).
     *
     * @param threshold score cutoff; rows with score < threshold are returned.
     * @param kind filter to MASTER or SALON; null = both.
     * @param city filter by city name (case-insensitive exact match).
     * @param limit page size (1..500).
     * @param offset starting row (for pagination).
     */
    @GetMapping
    @PreAuthorize("hasAuthority('STAFF')")
    fun list(
        @RequestParam(required = false, defaultValue = "60") threshold: Int,
        @RequestParam(required = false) kind: LocationQualityKind?,
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false, defaultValue = "100") limit: Int,
        @RequestParam(required = false, defaultValue = "0") offset: Int,
    ): ResponseEntity<ApiResponse<LocationQualityPageDto>> =
        ResponseEntity.ok(
            ApiResponse.success(
                service.listLowQuality(
                    threshold = threshold,
                    kind = kind,
                    city = city,
                    limit = limit,
                    offset = offset,
                ),
            ),
        )
}
