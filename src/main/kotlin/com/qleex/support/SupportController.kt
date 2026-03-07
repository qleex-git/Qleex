package com.qleex.support

import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.response.ApiResponse
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/support")
class SupportController(
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val assembler: AdminUserDtoAssembler,
) {

    @GetMapping("/bookings")
    fun listBookings(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<BookingDto>>> {
        val bookings = bookingRepository
            .findAll(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")))
            .map { BookingDto.from(it) }
            .toList()
        return ResponseEntity.ok(ApiResponse.success(bookings))
    }

    @GetMapping("/users")
    fun searchUsers(
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)

        val dtos = if (q.isNullOrBlank()) {
            val usersPage = userRepository.findAll(
                PageRequest.of(page, cappedSize, Sort.by(Sort.Direction.DESC, "createdAt")),
            )
            assembler.assemble(usersPage.content)
        } else {
            val identities = identityRepository
                .findTop200ByProviderUserIdContainingIgnoreCaseOrderByCreatedAtDesc(q)
            val distinctUsers = identities.map { it.user }.distinctBy { it.id }
            assembler.assemble(distinctUsers)
        }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @GetMapping("/tickets")
    fun listTickets(): ResponseEntity<ApiResponse<List<Any>>> {
        // TODO: реализовать тикеты
        return ResponseEntity.ok(ApiResponse.success(emptyList<Any>()))
    }
}
