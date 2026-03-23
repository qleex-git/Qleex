package com.qleex.favorites

import com.qleex.common.response.ApiResponse
import com.qleex.favorites.dto.FavoriteMasterCardDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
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
