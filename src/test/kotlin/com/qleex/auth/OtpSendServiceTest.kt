package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpIssue
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.DeliveryResult
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.notifications.transport.OtpEmailService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * Phase D — dedicated coverage for the C1.3 extraction.
 *
 * OtpSendService is the OTP-request half of the auth flow; verify
 * stays in AuthService (couples to user-creation). These tests pin
 * the audit + meter contracts that downstream observability + the
 * audit hash-chain depend on.
 */
@ExtendWith(MockitoExtension::class)
class OtpSendServiceTest {

    @Mock lateinit var otpCodeService: OtpCodeService
    @Mock lateinit var phoneCodeDeliveryService: PhoneCodeDeliveryService
    @Mock lateinit var otpEmailService: OtpEmailService
    @Mock lateinit var auditService: AuditService

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var service: OtpSendService

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        // OTP-send path now inspects the DeliveryResult (requireSentIfRetryable) —
        // an unstubbed mock would return null for the non-null result.
        org.mockito.Mockito.lenient().`when`(
            otpEmailService.sendCode(any(), any(), any(), any(), anyOrNull(), any()),
        ).thenReturn(com.qleex.notifications.delivery.DeliveryResult.Sent())
        service = OtpSendService(
            otpCodeService = otpCodeService,
            phoneCodeDeliveryService = phoneCodeDeliveryService,
            otpEmailService = otpEmailService,
            auditService = auditService,
            objectMapper = ObjectMapper(),
            meterRegistry = meterRegistry,
            otpCooldownSeconds = 60,
            otpTtlSeconds = 300,
        )
    }

    @Test
    fun `requestPhoneOtp generates code + sends + audits + meters`() {
        val issue = OtpIssue(
            otpId = UUID.randomUUID(),
            code = "123456",
            expiresAt = Instant.now().plusSeconds(300),
        )
        whenever(otpCodeService.generate(any(), eq(OtpType.PHONE))).thenReturn(issue)
        whenever(phoneCodeDeliveryService.send(any(), any(), any(), any()))
            .thenReturn(DeliveryResult(DeliveryChannel.SMS))

        val response = service.requestPhoneOtp("+79991234567", DeliveryChannel.SMS)

        assertEquals(DeliveryChannel.SMS, response.deliveryChannel)
        assertEquals(60, response.cooldownSeconds)
        assertEquals(300, response.expiresInSeconds)

        verify(phoneCodeDeliveryService).send(
            eq("+79991234567"), eq("123456"), eq(DeliveryChannel.SMS), eq(issue.otpId),
        )
        verify(auditService).log(
            action = eq("OTP_REQUESTED"),
            actorId = anyOrNull(),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        // Meter contract: otp.delivery{type=PHONE,provider=sms}
        val phoneMeter = meterRegistry.counter(
            "otp.delivery", "type", "PHONE", "provider", "sms",
        )
        assertEquals(1.0, phoneMeter.count())
    }

    @Test
    fun `requestPhoneOtp rolls back the OTP row when delivery fails, then rethrows`() {
        // Regression: a provider failure (smsc.ru auth/throttle, TG-Gateway
        // balance) used to leave the generate()-committed OTP row behind, whose
        // cooldown then 409-locked the user out of an immediate retry — the
        // user-visible "500, then 409". The request path must discard the row
        // and propagate the original error.
        val issue = OtpIssue(UUID.randomUUID(), "246810", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.PHONE))).thenReturn(issue)
        val boom = com.qleex.auth.sender.SenderException("smsc_ru", "2", "smsc.ru error: authorise error")
        whenever(phoneCodeDeliveryService.send(any(), any(), any(), any())).thenThrow(boom)

        val thrown = org.junit.jupiter.api.assertThrows<com.qleex.auth.sender.SenderException> {
            service.requestPhoneOtp("+79991234567", DeliveryChannel.SMS)
        }
        assertEquals(boom, thrown)
        // The just-issued row is rolled back so its cooldown can't lock the user.
        verify(otpCodeService).discard(eq(issue.otpId))
        // No audit/meter for a send that never reached the user.
        verify(auditService, org.mockito.kotlin.never()).log(
            action = any(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `requestPhoneOtp still rethrows the delivery error even if rollback fails`() {
        // Best-effort rollback: a failed discard() must NOT mask the original
        // provider error the caller (and GlobalExceptionHandler) needs to see.
        val issue = OtpIssue(UUID.randomUUID(), "135790", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.PHONE))).thenReturn(issue)
        val boom = com.qleex.auth.sender.SenderException("smsc_ru", null, "smsc.ru unreachable")
        whenever(phoneCodeDeliveryService.send(any(), any(), any(), any())).thenThrow(boom)
        whenever(otpCodeService.discard(any())).thenThrow(RuntimeException("db down"))

        val thrown = org.junit.jupiter.api.assertThrows<com.qleex.auth.sender.SenderException> {
            service.requestPhoneOtp("+79991234567", DeliveryChannel.SMS)
        }
        assertEquals(boom, thrown)
    }

    @Test
    fun `requestEmailOtp and requestStaffEmailOtp roll back the code when the email send fails`() {
        // Раньше откат был только у телефона: сбой Postbox оставлял строку, и её
        // кулдаун не давал запросить код повторно — в т.ч. сотруднику на вход.
        val clientIssue = OtpIssue(UUID.randomUUID(), "111111", Instant.now().plusSeconds(300))
        val staffIssue = OtpIssue(UUID.randomUUID(), "222222", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.EMAIL))).thenReturn(clientIssue)
        whenever(otpCodeService.generate(any(), eq(OtpType.EMAIL_STAFF))).thenReturn(staffIssue)
        org.mockito.kotlin.doThrow(IllegalStateException("postbox down")).whenever(otpEmailService).sendCode(
            to = any(),
            code = any(),
            locale = anyOrNull(),
            staff = any(),
            staffAudience = anyOrNull(),
            master = any(),
        )

        org.junit.jupiter.api.assertThrows<IllegalStateException> { service.requestEmailOtp("user@example.com") }
        org.junit.jupiter.api.assertThrows<IllegalStateException> { service.requestStaffEmailOtp("admin@example.com") }

        verify(otpCodeService).discard(eq(clientIssue.otpId))
        verify(otpCodeService).discard(eq(staffIssue.otpId))
    }

    @Test
    fun `requestEmailOtp emits otp_requests meter with EMAIL tag (client variant)`() {
        val issue = OtpIssue(UUID.randomUUID(), "654321", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.EMAIL))).thenReturn(issue)

        service.requestEmailOtp("user@example.com")

        verify(otpEmailService).sendCode(
            to = eq("user@example.com"),
            code = eq("654321"),
            locale = anyOrNull(),
            staff = eq(false),
            staffAudience = anyOrNull(),
            master = eq(false),
        )
        // Email variant uses otp.requests (no provider dimension).
        val emailMeter = meterRegistry.counter("otp.requests", "type", "EMAIL")
        assertEquals(1.0, emailMeter.count())
    }

    @Test
    fun `requestStaffEmailOtp routes audience to staff template variant + EMAIL_STAFF meter`() {
        val issue = OtpIssue(UUID.randomUUID(), "789012", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.EMAIL_STAFF))).thenReturn(issue)

        service.requestStaffEmailOtp("admin@example.com", StaffAudience.SUPPORT)

        verify(otpEmailService).sendCode(
            to = eq("admin@example.com"),
            code = eq("789012"),
            locale = anyOrNull(),
            staff = eq(true),
            staffAudience = eq(StaffAudience.SUPPORT),
            master = eq(false),
        )
        val staffMeter = meterRegistry.counter("otp.requests", "type", "EMAIL_STAFF")
        assertEquals(1.0, staffMeter.count())
    }

    @Test
    fun `requestPhoneOtp audit metadata masks the identifier — raw phone never appears`() {
        // Compliance-critical assertion: 152-ФЗ PII handling requires the
        // audit hash-chain entry NOT carry a raw phone number. Tested via
        // argument-captor on auditService.log(metadata=...) — the captured
        // JSON string must not contain any digit-for-digit substring of the
        // raw input. Regression sentinel for any future refactor that drops
        // the IdentifierMasker.mask(normalized) call.
        val issue = OtpIssue(UUID.randomUUID(), "111111", Instant.now().plusSeconds(300))
        whenever(otpCodeService.generate(any(), eq(OtpType.PHONE))).thenReturn(issue)
        whenever(phoneCodeDeliveryService.send(any(), any(), any(), any()))
            .thenReturn(DeliveryResult(DeliveryChannel.TELEGRAM))

        service.requestPhoneOtp("8 (999) 123-45-67")

        val metaCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = eq("OTP_REQUESTED"),
            actorId = anyOrNull(),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = metaCaptor.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        val metadata = metaCaptor.firstValue
        // Normalisation strips spaces/parens/dashes → +79991234567; the masker
        // then collapses the middle digits into `***`. Either the raw input
        // OR the unmasked normalisation appearing in audit is a regression.
        assertFalse(metadata.contains("1234567"), "raw last-7 digits leaked to audit metadata: $metadata")
        assertFalse(metadata.contains("9991234567"), "unmasked normalised phone leaked to audit metadata: $metadata")
        // Sanity: the metadata must still carry SOME identifier reference
        // (otherwise the audit row has no actor-tracing value at all).
        assertTrue(metadata.contains("identifier"), "expected 'identifier' key in metadata JSON: $metadata")
    }
}
