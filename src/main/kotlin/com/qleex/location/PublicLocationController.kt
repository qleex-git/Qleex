package com.qleex.location

import com.qleex.common.response.ApiResponse
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Public, read-only location metadata for the catalog filter UI. Currently
 * exposes the selectable metro / district lists that back the district / metro
 * filter chips on `GET /api/v1/public/masters`.
 *
 * The landmark seed data is Moscow-only today, so these lists are Moscow-only.
 */
@RestController
class PublicLocationController(
    private val landmarkService: LandmarkService,
) {
    /**
     * Distinct, name-ordered landmark options for a given `type`
     * (`METRO` | `DISTRICT`). Invalid types → 400.
     */
    @GetMapping("/api/v1/public/landmarks")
    fun listLandmarks(
        @RequestParam type: String,
    ): ResponseEntity<ApiResponse<List<LandmarkOptionDto>>> =
        ResponseEntity.ok(ApiResponse.success(landmarkService.listLandmarkOptions(type)))
}
