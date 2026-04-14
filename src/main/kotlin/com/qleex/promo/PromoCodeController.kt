package com.qleex.promo

import com.qleex.common.response.ApiResponse
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.dto.PromoValidationResultDto
import com.qleex.promo.dto.UserPromoCodeDto
import com.qleex.promo.dto.ValidatePromoCodeDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/promo-codes")
class PromoCodeController(
    private val promoCodeService: PromoCodeService,
) {
    @PostMapping("/validate")
    fun validate(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ValidatePromoCodeDto,
    ): ResponseEntity<ApiResponse<PromoValidationResultDto>> =
        ResponseEntity.ok(
            ApiResponse.success(
                promoCodeService.validate(
                    user.id!!, dto.code, dto.serviceId, dto.masterId, dto.paymentMode, dto.additionalServiceIds,
                )
            )
        )

    @GetMapping("/best")
    fun getBest(
        @AuthenticationPrincipal user: User,
        @RequestParam serviceId: UUID,
        @RequestParam masterId: UUID,
        @RequestParam(required = false) paymentMode: PaymentMode?,
    ): ResponseEntity<ApiResponse<PromoValidationResultDto?>> =
        ResponseEntity.ok(
            ApiResponse.success(
                promoCodeService.getBestForUser(
                    user.id!!, serviceId, masterId, paymentMode ?: PaymentMode.FULL_CARD,
                )
            )
        )

    @GetMapping("/mine")
    fun getMyPromoCodes(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<UserPromoCodeDto>>> =
        ResponseEntity.ok(ApiResponse.success(promoCodeService.getUserPromoCodes(user.id!!)))
}
