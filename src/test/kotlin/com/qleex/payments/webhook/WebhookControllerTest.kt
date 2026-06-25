package com.qleex.payments.webhook

import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.payments.entity.Payment
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.provider.TBankSigner
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.security.ClientIpResolver
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException

/**
 * Security-boundary tests for [WebhookController] (T-Bank notification endpoint), exercised by
 * calling `handleTBank(request, body)` directly.
 *
 * Plain unit test (NOT `@WebMvcTest`): `TBankProperties` is a constructor-bound
 * `@ConfigurationProperties` data class that the web slice tries — and fails — to re-bind. Every
 * branch under test (content-type 415, payments-disabled 200, forged-Token 403, dedup 200) lives
 * inside the controller method, so the unit form loses nothing. The endpoint is `permitAll` in
 * SecurityConfig — the Token HMAC IS the authentication.
 */
class WebhookControllerTest {

    private val webhookEventRepository: WebhookEventRepository = mock()
    private val paymentRepository: PaymentRepository = mock()
    private val cardBindingIntentRepository: CardBindingIntentRepository = mock()
    private val tBankSigner: TBankSigner = mock()
    private val tBankNormalizer: TBankNotificationNormalizer = mock()
    private val clientIpResolver: ClientIpResolver = mock()
    private val paymentsFlag: PaymentsFeatureFlag = mock()
    private val request: HttpServletRequest = mock()

    // The controller's phantom guard only does a `!= null` check on the looked-up Payment.
    private val knownPayment: Payment = mock()

    private val controller = WebhookController(
        webhookEventRepository = webhookEventRepository,
        paymentRepository = paymentRepository,
        cardBindingIntentRepository = cardBindingIntentRepository,
        tBankProperties = TBankProperties(webhookAllowedIps = emptyList()),
        tBankSigner = tBankSigner,
        tBankNormalizer = tBankNormalizer,
        objectMapper = tools.jackson.databind.json.JsonMapper.builder().build(),
        clientIpResolver = clientIpResolver,
        meterRegistry = SimpleMeterRegistry(),
        paymentsFlag = paymentsFlag,
        providerName = "STUB",
    )

    private val validBody =
        """{"TerminalKey":"test-term","PaymentId":4242,"Status":"CONFIRMED","OrderId":"order-1","Token":"abc"}"""

    @BeforeEach
    fun setUp() {
        whenever(clientIpResolver.resolve(any())).thenReturn("203.0.113.7")
    }

    private fun confirmedPayload() = TBankNotificationPayload(
        terminalKey = "test-term",
        orderId = "order-1",
        success = true,
        status = "CONFIRMED",
        paymentId = 4242L,
        errorCode = "",
        amount = 100_00L,
        cardId = null,
        pan = null,
        expDate = null,
        rebillId = null,
        token = "abc",
        data = null,
    )

    @Test
    fun `wrong Content-Type is rejected with 415 before any processing`() {
        whenever(request.contentType).thenReturn("text/plain")

        val resp = controller.handleTBank(request, validBody)

        assertEquals(415, resp.statusCode.value())
        verify(tBankSigner, never()).verifyNotification(any())
        verify(webhookEventRepository, never()).save(any())
    }

    @Test
    fun `payments disabled short-circuits to 200 OK without verifying signature`() {
        whenever(request.contentType).thenReturn("application/json")
        whenever(paymentsFlag.isEnabled).thenReturn(false)

        val resp = controller.handleTBank(request, validBody)

        assertEquals(200, resp.statusCode.value())
        assertEquals("OK", resp.body)
        verify(tBankSigner, never()).verifyNotification(any())
        verify(webhookEventRepository, never()).save(any())
    }

    @Test
    fun `invalid Token signature is rejected with 403`() {
        whenever(request.contentType).thenReturn("application/json")
        whenever(paymentsFlag.isEnabled).thenReturn(true)
        whenever(tBankSigner.verifyNotification(any())).thenReturn(false)

        val resp = controller.handleTBank(request, validBody)

        assertEquals(403, resp.statusCode.value())
        verify(webhookEventRepository, never()).save(any())
    }

    @Test
    fun `valid Token with known payment persists event and returns 200 OK`() {
        whenever(request.contentType).thenReturn("application/json")
        whenever(paymentsFlag.isEnabled).thenReturn(true)
        whenever(tBankSigner.verifyNotification(any())).thenReturn(true)
        whenever(tBankNormalizer.normalize(any())).thenReturn(confirmedPayload())
        whenever(tBankNormalizer.mapEventType("CONFIRMED")).thenReturn("tbank.confirmed")
        whenever(paymentRepository.findByExternalId("4242")).thenReturn(knownPayment)

        val resp = controller.handleTBank(request, validBody)

        assertEquals(200, resp.statusCode.value())
        assertEquals("OK", resp.body)
        verify(webhookEventRepository).save(any())
    }

    @Test
    fun `duplicate event (DataIntegrityViolation on save) is acknowledged with 200 OK`() {
        whenever(request.contentType).thenReturn("application/json")
        whenever(paymentsFlag.isEnabled).thenReturn(true)
        whenever(tBankSigner.verifyNotification(any())).thenReturn(true)
        whenever(tBankNormalizer.normalize(any())).thenReturn(confirmedPayload())
        whenever(tBankNormalizer.mapEventType("CONFIRMED")).thenReturn("tbank.confirmed")
        whenever(paymentRepository.findByExternalId("4242")).thenReturn(knownPayment)
        whenever(webhookEventRepository.save(any()))
            .thenThrow(DataIntegrityViolationException("uq_webhook_events violation"))

        val resp = controller.handleTBank(request, validBody)

        assertEquals(200, resp.statusCode.value())
        assertEquals("OK", resp.body)
    }
}
