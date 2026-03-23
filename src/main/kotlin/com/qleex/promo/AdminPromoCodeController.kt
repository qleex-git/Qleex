package com.qleex.promo

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.promo.dto.AdminPromoCodeDto
import com.qleex.promo.dto.CreatePromoCodeDto
import com.qleex.promo.dto.UpdatePromoCodeStatusDto
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.repository.PromoCodeRepository
import com.qleex.promo.repository.PromoUsageRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import jakarta.validation.Valid
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/promo-codes")
@PreAuthorize("hasRole('ADMIN') or hasRole('SUPER_ADMIN')")
class AdminPromoCodeController(
    private val promoCodeRepository: PromoCodeRepository,
    private val promoUsageRepository: PromoUsageRepository,
    private val userRepository: UserRepository,
) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminPromoCodeDto>>> {
        val pageable = PageRequest.of(page, size.coerceAtMost(100), Sort.by(Sort.Direction.DESC, "createdAt"))
        val codes = promoCodeRepository.findAll(pageable).content
        val dtos = codes.map { toAdminDto(it) }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @GetMapping("/{id}")
    fun getById(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminPromoCodeDto>> {
        val promo = promoCodeRepository.findById(id)
            .orElseThrow { NotFoundException("Promo code not found") }
        return ResponseEntity.ok(ApiResponse.success(toAdminDto(promo)))
    }

    @PostMapping
    @Transactional
    fun create(
        @Valid @RequestBody dto: CreatePromoCodeDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminPromoCodeDto>> {
        val owner = dto.ownerUserId?.let {
            userRepository.findById(it).orElseThrow { NotFoundException("Owner user not found") }
        }

        val promo = promoCodeRepository.save(
            PromoCode(
                code = dto.code.uppercase().trim(),
                type = dto.type,
                discountType = dto.discountType,
                discountValue = dto.discountValue,
                discountCapKopecks = dto.discountCapKopecks,
                minOrderKopecks = dto.minOrderKopecks,
                maxUsesTotal = dto.maxUsesTotal,
                maxUsesPerUser = dto.maxUsesPerUser,
                owner = owner,
                validFrom = dto.validFrom ?: Instant.now(),
                validUntil = dto.validUntil,
                description = dto.description,
            )
        )

        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(toAdminDto(promo)))
    }

    @PatchMapping("/{id}/status")
    @Transactional
    fun updateStatus(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpdatePromoCodeStatusDto,
    ): ResponseEntity<ApiResponse<AdminPromoCodeDto>> {
        val promo = promoCodeRepository.findById(id)
            .orElseThrow { NotFoundException("Promo code not found") }
        promo.status = PromoCodeStatus.valueOf(dto.status)
        promo.updatedAt = Instant.now()
        promoCodeRepository.save(promo)
        return ResponseEntity.ok(ApiResponse.success(toAdminDto(promo)))
    }

    private fun toAdminDto(promo: PromoCode): AdminPromoCodeDto {
        val effectiveUses = promoUsageRepository.countEffectiveUses(promo.id!!)
        return AdminPromoCodeDto(
            id = promo.id,
            code = promo.code,
            type = promo.type,
            discountType = promo.discountType,
            discountValue = promo.discountValue,
            discountCapKopecks = promo.discountCapKopecks,
            minOrderKopecks = promo.minOrderKopecks,
            maxUsesTotal = promo.maxUsesTotal,
            maxUsesPerUser = promo.maxUsesPerUser,
            status = promo.status.name,
            ownerUserId = promo.owner?.id,
            validFrom = promo.validFrom,
            validUntil = promo.validUntil,
            description = promo.description,
            effectiveUses = effectiveUses,
            createdAt = promo.createdAt,
        )
    }
}
