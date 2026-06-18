package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.notifications.transport.OtpEmailService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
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
    private val log = LoggerFactory.getLogger(OtpSendService::class.java)

    fun requestPhoneOtp(
        phone: String,
        channel: DeliveryChannel = DeliveryChannel.TELEGRAM,
    ): PhoneOtpResponseDto {
        val normalized = PhoneNormalizer.normalize(phone)
        val issue = otpCodeService.generate(normalized, OtpType.PHONE)
        // Delivery is the only step that can fail on a provider (smsc.ru auth /
        // throttle, Telegram-Gateway balance). generate() already committed the
        // OTP row in REQUIRES_NEW, so if send() throws we must roll that row
        // back — otherwise its cooldown locks the user out for 60s on a code
        // they never received (the "500 then 409" the user sees). Best-effort:
        // a failed rollback must not mask the original delivery error.
        val result = try {
            phoneCodeDeliveryService.send(normalized, issue.code, channel, issue.otpId)
        } catch (e: Exception) {
            runCatching { otpCodeService.discard(issue.otpId) }.onFailure {
                log.warn("Failed to roll back OTP {} after delivery failure: {}", issue.otpId, it.message)
            }
            throw e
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
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL)
        // master=true (request originated from master.qleex.com) → brand-distinct
        // otp-login-master template; otherwise the plain client otp-login.
        otpEmailService.sendCode(to = normalized, code = issue.code, staff = false, master = master)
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
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL_STAFF)
        // 2026-05-22 Phase C: `audience` picks otp-login-admin vs -support
        // template — derived from the request's Origin/Host in AuthController.
        otpEmailService.sendCode(
            to = normalized,
            code = issue.code,
            staff = true,
            staffAudience = audience,
        )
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
