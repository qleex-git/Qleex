package com.qleex.clientnotes

import com.qleex.clientnotes.dto.CreateVisitPhotoDto
import com.qleex.clientnotes.dto.UploadUrlResponse
import com.qleex.clientnotes.dto.VisitPhotoDto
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
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/masters/me/clients/{clientId}/photos")
@PreAuthorize("hasRole('MASTER')")
class VisitPhotoController(private val visitPhotoService: VisitPhotoService) {

    @PostMapping("/upload-url")
    fun requestUpload(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @Valid @RequestBody dto: CreateVisitPhotoDto,
    ): ResponseEntity<ApiResponse<UploadUrlResponse>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(visitPhotoService.requestUpload(user, clientId, dto)))

    @PostMapping("/{photoId}/confirm")
    fun confirmUpload(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @PathVariable photoId: UUID,
    ): ResponseEntity<ApiResponse<VisitPhotoDto>> =
        ResponseEntity.ok(ApiResponse.success(visitPhotoService.confirmUpload(user, clientId, photoId)))

    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @RequestParam(required = false) bookingId: UUID?,
    ): ResponseEntity<ApiResponse<List<VisitPhotoDto>>> =
        ResponseEntity.ok(ApiResponse.success(visitPhotoService.listByClient(user, clientId, bookingId)))

    @DeleteMapping("/{photoId}")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable clientId: UUID,
        @PathVariable photoId: UUID,
    ): ResponseEntity<Void> {
        visitPhotoService.delete(user, clientId, photoId)
        return ResponseEntity.noContent().build()
    }
}
