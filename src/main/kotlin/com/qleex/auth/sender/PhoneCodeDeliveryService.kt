package com.qleex.auth.sender

import com.qleex.auth.otp.OtpCodeRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Service
class PhoneCodeDeliveryService(
    private val telegramGateway: TelegramGatewayClient?,
    private val smsSender: SmsSender?,
    private val otpCodeRepository: OtpCodeRepository,
    private val transactionManager: PlatformTransactionManager,
    private val props: SenderProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PhoneCodeDeliveryService::class.java)
    private val txNew = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun send(phone: String, code: String, channel: DeliveryChannel, otpId: UUID): DeliveryResult = when (channel) {
        DeliveryChannel.TELEGRAM -> sendViaTelegram(phone, code, otpId)
        DeliveryChannel.SMS -> sendViaSms(phone, code)
    }

    private fun sendViaTelegram(phone: String, code: String, otpId: UUID): DeliveryResult {
        if (telegramGateway == null) {
            log.info("TG Gateway disabled, falling back to SMS for {}", maskPhone(phone))
            return sendViaSms(phone, code)
        }

        return try {
            // payload = otpId is opaque correlation metadata that Telegram
            // returns in delivery callbacks (when wired). Per spec it is NOT
            // an idempotency / dedup-billing key — re-send with same payload
            // is still billed. Spec-grade idempotency would use checkSendAbility
            // → reuse request_id (free second call); deferred to backlog.
            val result = telegramGateway.sendVerificationMessage(phone, code, payload = otpId.toString())

            when (props.telegramGateway.fallbackMode) {
                SenderProperties.FallbackMode.AFTER_DELAY ->
                    scheduleFallbackCheck(phone, code, result.requestId, otpId)
                else -> {}
            }

            DeliveryResult(channel = DeliveryChannel.TELEGRAM, requestId = result.requestId)
        } catch (e: Exception) {
            log.warn("TG Gateway failed for {}: {}", maskPhone(phone), e.message)
            when (props.telegramGateway.fallbackMode) {
                SenderProperties.FallbackMode.DISABLED -> throw e
                else -> {
                    log.info("Immediate SMS fallback for {}", maskPhone(phone))
                    sendViaSms(phone, code)
                }
            }
        }
    }

    private fun scheduleFallbackCheck(phone: String, code: String, requestId: String, otpId: UUID) {
        Thread.startVirtualThread {
            try {
                Thread.sleep(Duration.ofSeconds(props.telegramGateway.fallbackDelaySeconds))
                runFallbackCheck(phone, code, requestId, otpId)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                log.error("Fallback check failed for {}: {}", maskPhone(phone), e.message)
            }
        }
    }

    private fun runFallbackCheck(phone: String, code: String, requestId: String, otpId: UUID) {
        txNew.executeWithoutResult {
            val otp = otpCodeRepository.findById(otpId).orElse(null) ?: return@executeWithoutResult
            if (otp.verifiedAt != null) return@executeWithoutResult
            if (otp.expiresAt.isBefore(clock.instant())) return@executeWithoutResult
            if (otp.fallbackSent) return@executeWithoutResult

            val status = telegramGateway!!.checkDeliveryStatus(requestId)
            if (status in listOf("delivered", "read")) return@executeWithoutResult

            log.info("TG not delivered (status={}) after {}s for {}, sending SMS fallback",
                status, props.telegramGateway.fallbackDelaySeconds, maskPhone(phone))

            val sender = smsSender
                ?: run { log.error("No SMS sender for fallback"); return@executeWithoutResult }
            sender.sendSms(phone, "Qleex: код $code")

            otp.fallbackSent = true
            otpCodeRepository.save(otp)

            meterRegistry.counter("otp.delivery.fallback", "from", "tg_gateway", "to", "smsc_ru").increment()

            // Best-effort revoke so Telegram doesn't keep the verification slot
            // open until ttl naturally expires — TTL refund triggers automatically
            // on expiry, but explicit revoke speeds up the billing reconciliation
            // and finalises the request status. Outside the OTP-row tx because
            // success of the revoke is not a precondition for the SMS we just sent.
            // Per docs: returns False if message already delivered/read — that's
            // fine, we still owe the user the SMS we already sent.
            telegramGateway!!.revokeVerificationMessage(requestId)
        }
    }

    private fun sendViaSms(phone: String, code: String): DeliveryResult {
        val sender = smsSender
            ?: throw SenderException("sms", null, "No SMS sender available")
        sender.sendSms(phone, "Qleex: код $code")
        return DeliveryResult(channel = DeliveryChannel.SMS)
    }
}

fun maskPhone(phone: String): String =
    if (phone.length >= 6) phone.take(4) + "*".repeat(phone.length - 6) + phone.takeLast(2)
    else "***"

data class DeliveryResult(
    val channel: DeliveryChannel,
    val requestId: String? = null,
)
