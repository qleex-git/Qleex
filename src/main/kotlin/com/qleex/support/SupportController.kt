package com.qleex.support

import com.qleex.admin.dto.AdminUserDto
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
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        val users = if (q.isNullOrBlank()) {
            userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                .map { user ->
                    AdminUserDto.from(user, identityRepository.findAllByUserId(user.id!!))
                }
        } else {
            identityRepository.findAllByProviderUserIdContainingIgnoreCase(q)
                .map { identity ->
                    AdminUserDto.from(identity.user, identityRepository.findAllByUserId(identity.user.id!!))
                }
                .distinctBy { it.id }
        }
        return ResponseEntity.ok(ApiResponse.success(users))
    }

    @GetMapping("/tickets")
    fun listTickets(): ResponseEntity<ApiResponse<List<Any>>> {
        // TODO: реализовать тикеты
        return ResponseEntity.ok(ApiResponse.success(emptyList<Any>()))
    }
}
