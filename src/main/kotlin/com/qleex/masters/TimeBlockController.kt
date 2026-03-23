package com.qleex.masters

import com.qleex.common.response.ApiResponse
import com.qleex.masters.dto.CreateTimeBlockDto
import com.qleex.masters.dto.TimeBlockDto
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
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/masters/me/time-blocks")
@PreAuthorize("hasRole('MASTER')")
class TimeBlockController(private val timeBlockService: TimeBlockService) {

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateTimeBlockDto,
    ): ResponseEntity<ApiResponse<TimeBlockDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(timeBlockService.create(user, dto)))

    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
        @RequestParam from: Instant,
        @RequestParam to: Instant,
    ): ResponseEntity<ApiResponse<List<TimeBlockDto>>> =
        ResponseEntity.ok(ApiResponse.success(timeBlockService.list(user, from, to)))

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        timeBlockService.delete(user, id)
        return ResponseEntity.noContent().build()
    }
}
