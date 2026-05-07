package com.qleex.cities

import com.qleex.cities.dto.CityDetectionResultDto
import com.qleex.common.response.ApiResponse
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * `GET /api/v1/public/cities/detect` — anonymous endpoint, returns the
 * inferred city for the caller's IP. Rate-limited via category `geo_detect`
 * (see [com.qleex.security.RateLimitFilter]).
 *
 * Gated by `app.geo.auto-detect-enabled` — when false, the bean isn't
 * registered and the endpoint returns 404. This is the documented kill
 * switch in `docs/runbooks/geo-rollback.md` for emergency disable.
 *
 * Lives in its own controller to keep [com.qleex.masters.MasterController]
 * focused on master-domain operations and to make the cities package
 * self-contained for the geo work.
 */
@RestController
@ConditionalOnProperty(
    prefix = "app.geo",
    name = ["auto-detect-enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class CityDetectionController(
    private val cityDetectionService: CityDetectionService,
) {

    @GetMapping("/api/v1/public/cities/detect")
    fun detect(
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<CityDetectionResultDto>> =
        ResponseEntity.ok(ApiResponse.success(cityDetectionService.detect(request)))
}
