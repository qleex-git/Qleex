package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.otp.issueAndDeliver
import com.qleex.auth.otp.requireSentIfRetryable
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.notifications.transport.OtpEmailService
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper

/**
 * Phase C1.3 — extracted from AuthService 1115-LoC monolith. Owns the
 * OTP REQUEST path (send code via Telegram/SMS/email + audit + meter).
 *
 * Does NOT own verify — that stays in AuthService because verify is
 * coupled to user lookup + token issuance via `verifyOtpAndIssueTokens`.
 * A future cut (C1.4) could pull the verify path once the user-creation
 * flow is similarly extracted.
 */
@Service
class OtpSendService(
    private val otpCodeService: OtpCodeService,
    private val phoneCodeDeliveryService: PhoneCodeDeliveryService,
    private val otpEmailService: OtpEmailService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val otpCooldownSeconds: Int = 60,
    @Value("\${app.auth.otp.ttl-seconds}") private val otpTtlSeconds: Int = 300,
) {
    fun requestPhoneOtp(
        phone: String,
        channel: DeliveryChannel = DeliveryChannel.TELEGRAM,
    ): PhoneOtpResponseDto {
        val normalized = PhoneNormalizer.normalize(phone)
        // Delivery can fail on a provider (smsc.ru auth / throttle, Telegram-Gateway
        // balance) — issueAndDeliver rolls the issued row back so its cooldown does
        // not lock the user out on a code they never received.
        val result = otpCodeService.issueAndDeliver(normalized, OtpType.PHONE) { issue ->
            phoneCodeDeliveryService.send(normalized, issue.code, channel, issue.otpId)
        }
        meterRegistry.counter(
            "otp.delivery",
            "type", "PHONE",
            "provider", result.channel.name.lowercase(),
        ).increment()
        auditService.log(
            action = "OTP_REQUESTED",
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "type" to "PHONE",
                    "identifier" to IdentifierMasker.mask(normalized),
                    "channel" to result.channel.name,
                ),
            ),
        )
        return PhoneOtpResponseDto(
            deliveryChannel = result.channel,
            cooldownSeconds = otpCooldownSeconds,
            expiresInSeconds = otpTtlSeconds,
        )
    }

    fun requestEmailOtp(email: String, master: Boolean = false) {
        val normalized = EmailNormalizer.normalize(email)
        // master=true (request originated from master.qleex.com) → brand-distinct
        // otp-login-master template; otherwise the plain client otp-login.
        otpCodeService.issueAndDeliver(normalized, OtpType.EMAIL) { issue ->
            otpEmailService.sendCode(to = normalized, code = issue.code, staff = false, master = master)
                .requireSentIfRetryable()
        }
        meterRegistry.counter("otp.requests", "type", "EMAIL").increment()
        auditService.log(
            action = "OTP_REQUESTED",
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "type" to "EMAIL",
                    "identifier" to IdentifierMasker.mask(normalized),
                ),
            ),
        )
    }

    fun requestStaffEmailOtp(
        email: String,
        audience: StaffAudience = StaffAudience.ADMIN,
    ) {
        val normalized = EmailNormalizer.normalize(email)
        // 2026-05-22 Phase C: `audience` picks otp-login-admin vs -support
        // template — derived from the request's Origin/Host in AuthController.
        otpCodeService.issueAndDeliver(normalized, OtpType.EMAIL_STAFF) { issue ->
            otpEmailService.sendCode(
                to = normalized,
                code = issue.code,
                staff = true,
                staffAudience = audience,
            ).requireSentIfRetryable()
        }
        meterRegistry.counter("otp.requests", "type", "EMAIL_STAFF").increment()
        auditService.log(
            action = "OTP_REQUESTED",
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "type" to "EMAIL_STAFF",
                    "identifier" to IdentifierMasker.mask(normalized),
                    "audience" to audience.name,
                ),
            ),
        )
    }
}
