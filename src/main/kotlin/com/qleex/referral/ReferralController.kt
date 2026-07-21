package com.qleex.referral

import com.qleex.common.response.ApiResponse
import com.qleex.referral.dto.ClaimReferralRequestDto
import com.qleex.referral.dto.ClaimReferralResultDto
import com.qleex.referral.dto.MyReferralDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Реферальная программа для любого аутентифицированного пользователя
 * (зона `api/v1/app` — CLIENT и MASTER). Обе ручки закрыты флагом
 * `app.referral.enabled` внутри сервиса.
 */
@RestController
@RequestMapping("/api/v1/app/referrals")
class ReferralController(
    private val referralService: ReferralService,
) {
    /** Персональный код, ссылка для шеринга и статистика. Код создаётся лениво. */
    @GetMapping("/me")
    fun me(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<MyReferralDto>> =
        ResponseEntity.ok(ApiResponse.success(referralService.myReferral(user)))

    /**
     * Подтверждение `?ref=CODE`, запомненного фронтом до регистрации. Отдельная
     * ручка вместо правки пяти auth-флоу (phone / email / telegram-deeplink /
     * TMA / OAuth).
     */
    @PostMapping("/claim")
    fun claim(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody request: ClaimReferralRequestDto,
    ): ResponseEntity<ApiResponse<ClaimReferralResultDto>> =
        ResponseEntity.ok(ApiResponse.success(referralService.claim(user, request.code)))
}
