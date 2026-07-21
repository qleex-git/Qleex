package com.qleex.favorites

import com.qleex.common.response.ApiResponse
import com.qleex.favorites.dto.BulkAddFavoritesRequest
import com.qleex.favorites.dto.BulkFavoritesResultDto
import com.qleex.favorites.dto.FavoriteMasterCardDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/favorites")
class FavoriteController(
    private val favoriteService: FavoriteService,
) {

    @PostMapping("/{masterId}")
    fun addFavorite(
        @AuthenticationPrincipal user: User,
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        favoriteService.addFavorite(user, masterId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    /**
     * Bulk add — one transaction, one cache eviction, one milestone pass.
     *
     * Always 200 with per-id verdicts: a merge must not fail wholesale because
     * one master was deleted or banned. The only 4xx is a malformed or
     * oversize request (`> BULK_FAVORITES_MAX_IDS` ids → 400 via `@Valid`,
     * nothing written).
     *
     * No `@PreAuthorize`: the whole `/api/v1/app` zone is `authenticated()` and the
     * single-add path this replaces has no role guard either. Adding one here
     * would make the bulk merge fail for a MASTER-context account that can
     * favourite masters one at a time.
     */
    @PostMapping("/bulk")
    fun addFavoritesBulk(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody request: BulkAddFavoritesRequest,
    ): ResponseEntity<ApiResponse<BulkFavoritesResultDto>> =
        ResponseEntity.ok(ApiResponse.success(favoriteService.addFavoritesBulk(user, request.masterIds)))

    @DeleteMapping("/{masterId}")
    fun removeFavorite(
        @AuthenticationPrincipal user: User,
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        favoriteService.removeFavorite(user, masterId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @GetMapping
    fun getFavorites(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<MasterProfileSummaryDto>>> =
        ResponseEntity.ok(ApiResponse.success(favoriteService.getFavoriteMasters(user)))

    @GetMapping("/ids")
    fun getFavoriteIds(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<Set<UUID>>> =
        ResponseEntity.ok(ApiResponse.success(favoriteService.getFavoriteIds(user.id!!)))

    @GetMapping("/enriched")
    fun getFavoritesEnriched(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<FavoriteMasterCardDto>>> =
        ResponseEntity.ok(ApiResponse.success(favoriteService.getFavoriteMastersEnriched(user)))
}
