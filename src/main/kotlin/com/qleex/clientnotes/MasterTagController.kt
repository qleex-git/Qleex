package com.qleex.clientnotes

import com.qleex.clientnotes.dto.CreateTagDto
import com.qleex.clientnotes.dto.TagDto
import com.qleex.clientnotes.dto.UpdateTagDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@PreAuthorize("hasRole('MASTER')")
class MasterTagController(
    private val masterTagService: MasterTagService,
) {
    @PostMapping("/api/v1/app/masters/me/tags")
    fun createTag(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateTagDto,
    ): ResponseEntity<ApiResponse<TagDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterTagService.createTag(user, dto)))

    @GetMapping("/api/v1/app/masters/me/tags")
    fun getTags(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<TagDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterTagService.getTags(user)))

    @PutMapping("/api/v1/app/masters/me/tags/{tagId}")
    fun updateTag(
        @AuthenticationPrincipal user: User,
        @PathVariable tagId: UUID,
        @Valid @RequestBody dto: UpdateTagDto,
    ): ResponseEntity<ApiResponse<TagDto>> =
        ResponseEntity.ok(ApiResponse.success(masterTagService.updateTag(user, tagId, dto)))

    @DeleteMapping("/api/v1/app/masters/me/tags/{tagId}")
    fun deleteTag(
        @AuthenticationPrincipal user: User,
        @PathVariable tagId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        masterTagService.deleteTag(user, tagId)
        return ResponseEntity.ok(ApiResponse(success = true, data = null, message = "Tag deleted"))
    }

    @PostMapping("/api/v1/app/masters/me/client-tags/{clientId}/{tagId}")
    fun assignTag(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @PathVariable tagId: UUID,
    ): ResponseEntity<ApiResponse<TagDto>> =
        ResponseEntity.ok(ApiResponse.success(masterTagService.assignTag(user, clientId, tagId)))

    @DeleteMapping("/api/v1/app/masters/me/client-tags/{clientId}/{tagId}")
    fun removeTag(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @PathVariable tagId: UUID,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        masterTagService.removeTag(user, clientId, tagId)
        return ResponseEntity.ok(ApiResponse(success = true, data = null, message = "Tag removed"))
    }
}
