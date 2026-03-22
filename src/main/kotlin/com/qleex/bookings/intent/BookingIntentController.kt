package com.qleex.bookings.intent

import com.qleex.bookings.intent.dto.BookingIntentDto
import com.qleex.bookings.intent.dto.CreateBookingIntentDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/booking-intents")
class BookingIntentController(private val intentService: BookingIntentService) {

    @PostMapping
    fun create(
        @AuthenticationPrincipal user: User,
        @RequestBody dto: CreateBookingIntentDto,
    ): ResponseEntity<ApiResponse<BookingIntentDto>> {
        val intent = intentService.recordIntent(user, dto)
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(BookingIntentDto(id = intent.id!!)))
    }

    @DeleteMapping("/{id}")
    fun dismiss(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        intentService.dismissIntent(user, id)
        return ResponseEntity.noContent().build()
    }
}
