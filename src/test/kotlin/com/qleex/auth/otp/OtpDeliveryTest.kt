package com.qleex.auth.otp

import com.qleex.auth.sender.SenderException
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.enums.FailureClass
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Выданный, но не доставленный код должен удаляться: иначе его кулдаун (60с) и
 * слот в окне «3 за 10 минут» не дают пользователю запросить код, которого он
 * так и не получил. До 2026-09-25 так делал только вход по телефону — email-вход,
 * вход сотрудников, добавление/смена телефона и email и Telegram-вход — нет.
 */
class OtpDeliveryTest {

    private val otpCodeService: OtpCodeService = mock()
    private val otpId = UUID.randomUUID()

    init {
        whenever(otpCodeService.generate("id", OtpType.EMAIL))
            .thenReturn(OtpIssue(otpId, "123456", Instant.now().plusSeconds(300)))
    }

    @Test
    fun `successful delivery keeps the code and returns the delivery result`() {
        val result = otpCodeService.issueAndDeliver("id", OtpType.EMAIL) { "sent:${it.code}" }

        assertEquals("sent:123456", result)
        verify(otpCodeService, never()).discard(any())
    }

    @Test
    fun `failed delivery discards the code and rethrows the original error`() {
        val boom = IllegalStateException("postbox down")

        val thrown = assertThrows<IllegalStateException> {
            otpCodeService.issueAndDeliver("id", OtpType.EMAIL) { throw boom }
        }

        assertSame(boom, thrown)
        verify(otpCodeService).discard(otpId)
    }

    @Test
    fun `a failing rollback does not mask the delivery error`() {
        doThrow(RuntimeException("db down")).whenever(otpCodeService).discard(otpId)

        val thrown = assertThrows<IllegalStateException> {
            otpCodeService.issueAndDeliver("id", OtpType.EMAIL) { throw IllegalStateException("postbox down") }
        }

        assertEquals("postbox down", thrown.message)
    }

    @Test
    fun `provider-side email failures surface so the user can retry`() {
        for (failure in listOf(FailureClass.TRANSIENT, FailureClass.RATE_LIMITED)) {
            val ex = assertThrows<SenderException> {
                DeliveryResult.Failed(failure, "postbox 5xx").requireSentIfRetryable()
            }
            assertEquals(failure.name, ex.errorCode)
        }
    }

    @Test
    fun `recipient-side email failures stay silent so addresses cannot be probed`() {
        for (failure in listOf(FailureClass.PERMANENT, FailureClass.INVALID_RECIPIENT)) {
            val result = DeliveryResult.Failed(failure, "suppressed")
            assertSame(result, result.requireSentIfRetryable())
        }
        val sent = DeliveryResult.Sent("msg-1")
        assertSame(sent, sent.requireSentIfRetryable())
    }
}
