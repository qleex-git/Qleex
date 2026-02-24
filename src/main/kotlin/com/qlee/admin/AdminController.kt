package com.qlee.admin

import com.qlee.admin.dto.*
import com.qlee.audit.AuditRepository
import com.qlee.bookings.dto.BookingDto
import com.qlee.bookings.enums.BookingStatus
import com.qlee.bookings.repository.BookingRepository
import com.qlee.common.exception.NotFoundException
import com.qlee.common.response.ApiResponse
import com.qlee.masters.repository.MasterProfileRepository
import com.qlee.users.repository.UserAuthIdentityRepository
import com.qlee.users.repository.UserRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin")
class AdminController(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditRepository: AuditRepository,
) {

    @GetMapping("/stats")
    fun stats(): ResponseEntity<ApiResponse<StatsDto>> {
        val stats = StatsDto(
            totalUsers = userRepository.count(),
            totalMasters = masterRepository.count(),
            totalBookings = bookingRepository.count(),
            pendingBookings = bookingRepository.findAll()
                .count { it.status == BookingStatus.PENDING }.toLong(),
        )
        return ResponseEntity.ok(ApiResponse.success(stats))
    }

    @GetMapping("/users")
    fun listUsers(): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        val users = userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
            .map { user ->
                val identities = identityRepository.findAllByUserId(user.id!!)
                AdminUserDto.from(user, identities)
            }
        return ResponseEntity.ok(ApiResponse.success(users))
    }

    @GetMapping("/users/{id}")
    fun getUser(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminUserDto>> {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val identities = identityRepository.findAllByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(user, identities)))
    }

    @PatchMapping("/users/{id}/role")
    fun changeRole(
        @PathVariable id: UUID,
        @RequestBody dto: ChangeRoleDto,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        userRepository.updateRole(id, dto.role)
        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities)))
    }

    @PatchMapping("/users/{id}/status")
    fun changeStatus(
        @PathVariable id: UUID,
        @RequestBody dto: ChangeStatusDto,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        userRepository.updateStatus(id, dto.status)
        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities)))
    }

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

    @GetMapping("/audit")
    fun listAudit(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "100") size: Int,
    ): ResponseEntity<ApiResponse<List<AuditEventDto>>> {
        val events = auditRepository
            .findAll(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")))
            .map { AuditEventDto.from(it) }
            .toList()
        return ResponseEntity.ok(ApiResponse.success(events))
    }
}
