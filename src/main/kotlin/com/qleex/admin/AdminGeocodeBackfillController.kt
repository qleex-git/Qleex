package com.qleex.admin

import com.qleex.common.response.ApiResponse
import com.qleex.location.BackfillKind
import com.qleex.location.GeocodeBackfillResult
import com.qleex.location.GeocodeBackfillService
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Admin-triggered bulk geocoder for legacy master/salon rows with a typed
 * address but no coordinates. Default `dryRun=true` (calls DaData, persists
 * nothing) so an operator can gauge hit-rate before committing. Iterate
 * `?dryRun=false&limit=50` until the response's `remaining` reaches 0.
 *
 * Notes for operators:
 *  - `limit` is clamped to a small synchronous ceiling (the request runs inline
 *    and must finish under the proxy timeout) — the response `note` says so.
 *  - `kind=ALL` shares ONE budget across masters+salons, so it never exceeds
 *    `limit` total DaData calls.
 *  - **`dryRun=true` still consumes the shared daily DaData budget** (it really
 *    calls DaData) — preview sparingly. `resolved` = DaData hits, `geocoded` =
 *    rows actually written (0 in dryRun).
 *
 * Gated by `PERM_VIEW_LOCATION_QUALITY` (ADMIN/SUPER_ADMIN). Live writes also
 * require `app.geo.dadata.backfill-enabled=true`.
 */
@RestController
@RequestMapping("/api/v1/admin/geocode-backfill")
@PreAuthorize("hasAuthority('PERM_VIEW_LOCATION_QUALITY')")
class AdminGeocodeBackfillController(
    private val service: GeocodeBackfillService,
) {
    @PostMapping
    fun run(
        @RequestParam(required = false, defaultValue = "ALL") kind: BackfillKind,
        @RequestParam(required = false, defaultValue = "100") limit: Int,
        @RequestParam(required = false, defaultValue = "true") dryRun: Boolean,
    ): ResponseEntity<ApiResponse<GeocodeBackfillResult>> =
        ResponseEntity.ok(ApiResponse.success(service.run(kind, limit, dryRun)))
}
