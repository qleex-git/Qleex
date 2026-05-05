package com.qleex.giftcards

import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.giftcards.dto.GiftCardCheckDto
import com.qleex.giftcards.dto.GiftCardCheckResultDto
import com.qleex.giftcards.dto.GiftCardDto
import com.qleex.giftcards.dto.GiftCardRedeemDto
import com.qleex.giftcards.dto.PurchaseGiftCardDto
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.users.entity.User
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import io.micrometer.core.instrument.MeterRegistry
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

@RestController
@RequestMapping("/api/v1/app/gift-cards")
class GiftCardController(
    private val giftCardService: GiftCardService,
    private val meterRegistry: MeterRegistry,
    private val paymentsFlag: PaymentsFeatureFlag,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    // F43 / F66: per-user rate limit on `/check`. The endpoint accepts
    // arbitrary codes from the request body, and the DB miss-vs-hit timing
    // differential gives an attacker a side-channel for valid-code
    // enumeration. 30 checks per 5-minute window per signed-in user is far
    // above any legitimate "verifying my own gift card" flow but bounds
    // adversarial scanning to ~3.5k attempts/day per account.
    private val checkBuckets = Caffeine.newBuilder()
        .maximumSize(50_000)
        .expireAfterAccess(30, TimeUnit.MINUTES)
        .build<UUID, Bucket>()

    private fun newCheckBucket(): Bucket = Bucket.builder()
        .addLimit(Bandwidth.builder().capacity(30).refillGreedy(30, Duration.ofMinutes(5)).build())
        .build()

    @PostMapping
    fun purchase(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PurchaseGiftCardDto,
    ): ResponseEntity<ApiResponse<GiftCardDto>> {
        paymentsFlag.require()
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(giftCardService.purchase(user, dto)))
    }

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
    ): ResponseEntity<ApiResponse<GiftCardDto>> {
        paymentsFlag.require()
        return ResponseEntity.ok(ApiResponse.success(giftCardService.redeem(user, dto.code)))
    }

    @PostMapping("/check")
    fun check(
        @AuthenticationPrincipal user: User,
        @RequestBody dto: GiftCardCheckDto,
    ): ResponseEntity<ApiResponse<GiftCardCheckResultDto>> {
        val bucket = checkBuckets.get(user.id!!) { newCheckBucket() }!!
        if (!bucket.tryConsume(1)) {
            log.warn("Gift-card check rate limit exceeded for userId={}", user.id)
            meterRegistry.counter("giftcard_check_rate_limit_blocked_total").increment()
            throw BusinessRuleException("Слишком много запросов, попробуйте позже")
        }
        return ResponseEntity.ok(ApiResponse.success(giftCardService.check(dto.code)))
    }
}
