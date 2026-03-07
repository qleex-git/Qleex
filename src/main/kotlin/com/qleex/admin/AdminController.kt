package com.qleex.admin

import com.qleex.admin.dto.*
import com.qleex.audit.AuditRepository
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.cache.annotation.CacheEvict
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import java.math.BigDecimal
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin")
class AdminController(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditRepository: AuditRepository,
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val assembler: AdminUserDtoAssembler,
) {

    @GetMapping("/stats")
    fun stats(): ResponseEntity<ApiResponse<StatsDto>> {
        val stats = StatsDto(
            totalUsers = userRepository.count(),
            totalMasters = masterRepository.count(),
            totalBookings = bookingRepository.count(),
            pendingBookings = bookingRepository.countByStatus(BookingStatus.PENDING),
        )
        return ResponseEntity.ok(ApiResponse.success(stats))
    }

    @GetMapping("/users")
    fun listUsers(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val usersPage = userRepository.findAll(
            PageRequest.of(page, cappedSize, Sort.by(Sort.Direction.DESC, "createdAt")),
        )
        return ResponseEntity.ok(ApiResponse.success(assembler.assemble(usersPage.content)))
    }

    @GetMapping("/users/{id}")
    fun getUser(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminUserDto>> {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(user, identities, master)))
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
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities, master)))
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
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities, master)))
    }

    @PatchMapping("/users/{id}/platform-fee")
    @Transactional
    fun changePlatformFee(
        @PathVariable id: UUID,
        @RequestBody dto: ChangePlatformFeeDto,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val master = masterRepository.findByUserId(id)
            ?: throw BusinessRuleException("User is not a master")
        if (dto.platformFeePercent < BigDecimal.ZERO || dto.platformFeePercent > BigDecimal(100)) {
            throw BusinessRuleException("Fee must be between 0 and 100")
        }
        master.platformFeePercent = dto.platformFeePercent
        masterRepository.save(master)
        val identities = identityRepository.findAllByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(user, identities, master)))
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

    @PatchMapping("/masters/{masterId}/featured")
    @Transactional
    @CacheEvict(value = ["masters-list"], allEntries = true)
    fun toggleFeatured(
        @PathVariable masterId: UUID,
        @RequestBody dto: ToggleFeaturedDto,
    ): ResponseEntity<ApiResponse<FeaturedMasterDto>> {
        val master = masterRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        master.isFeatured = dto.featured
        master.updatedAt = java.time.Instant.now()
        masterRepository.save(master)
        return ResponseEntity.ok(ApiResponse.success(FeaturedMasterDto(masterId, master.isFeatured)))
    }

    @GetMapping("/portfolio")
    fun listPortfolio(
        @RequestParam(required = false) status: ModerationStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminPortfolioPhotoDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val pageable = PageRequest.of(page, cappedSize)
        val photosPage = if (status != null) {
            portfolioPhotoRepository.findAllWithMasterByModerationStatus(status, pageable)
        } else {
            portfolioPhotoRepository.findAllWithMaster(pageable)
        }
        val dtos = photosPage.content.map { AdminPortfolioPhotoDto.from(it) }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @PatchMapping("/portfolio/{photoId}/moderate")
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun moderatePortfolioPhoto(
        @PathVariable photoId: UUID,
        @RequestParam status: ModerationStatus,
    ): ResponseEntity<ApiResponse<Unit>> {
        val photo = portfolioPhotoRepository.findById(photoId)
            .orElseThrow { NotFoundException("Photo not found") }
        photo.moderationStatus = status
        portfolioPhotoRepository.save(photo)
        return ResponseEntity.ok(ApiResponse.success(Unit))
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
