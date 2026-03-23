package com.qleex.giftcards

import com.qleex.common.response.ApiResponse
import com.qleex.giftcards.dto.GiftCardCheckDto
import com.qleex.giftcards.dto.GiftCardCheckResultDto
import com.qleex.giftcards.dto.GiftCardDto
import com.qleex.giftcards.dto.GiftCardRedeemDto
import com.qleex.giftcards.dto.PurchaseGiftCardDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app/gift-cards")
class GiftCardController(private val giftCardService: GiftCardService) {

    @PostMapping
    fun purchase(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PurchaseGiftCardDto,
    ): ResponseEntity<ApiResponse<GiftCardDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(giftCardService.purchase(user, dto)))

    @GetMapping
    fun myPurchased(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<GiftCardDto>>> =
        ResponseEntity.ok(ApiResponse.success(giftCardService.myPurchased(user)))

    @GetMapping("/received")
    fun myReceived(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<GiftCardDto>>> =
        ResponseEntity.ok(ApiResponse.success(giftCardService.myReceived(user)))

    @PostMapping("/redeem")
    fun redeem(
        @AuthenticationPrincipal user: User,
        @RequestBody dto: GiftCardRedeemDto,
    ): ResponseEntity<ApiResponse<GiftCardDto>> =
        ResponseEntity.ok(ApiResponse.success(giftCardService.redeem(user, dto.code)))

    @PostMapping("/check")
    fun check(
        @AuthenticationPrincipal user: User,
        @RequestBody dto: GiftCardCheckDto,
    ): ResponseEntity<ApiResponse<GiftCardCheckResultDto>> =
        ResponseEntity.ok(ApiResponse.success(giftCardService.check(dto.code)))
}
