package com.qleex.payments.provider

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TBankPaymentProviderPortTest {

    private val props = TBankProperties(
        terminalKey = "TestTerminal",
        password = "TestPassword",
        returnUrl = "https://qleex.com/return",
        holdDurationDays = 7,
    )
    private val signer = TBankSigner(props)

    // We test mapStatus directly since it's the core logic
    // HTTP integration tests are done in E2E with test terminal

    @Test
    fun `mapStatus - NEW is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("NEW"))
    }

    @Test
    fun `mapStatus - FORM_SHOWED is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("FORM_SHOWED"))
    }

    @Test
    fun `mapStatus - AUTHORIZING is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("AUTHORIZING"))
    }

    @Test
    fun `mapStatus - 3DS_CHECKING is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("3DS_CHECKING"))
    }

    @Test
    fun `mapStatus - 3DS_CHECKED is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("3DS_CHECKED"))
    }

    @Test
    fun `mapStatus - AUTHORIZED is WAITING_FOR_CAPTURE`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.WAITING_FOR_CAPTURE, port.mapStatus("AUTHORIZED"))
    }

    @Test
    fun `mapStatus - CONFIRMING is SUCCEEDED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.SUCCEEDED, port.mapStatus("CONFIRMING"))
    }

    @Test
    fun `mapStatus - CONFIRMED is SUCCEEDED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.SUCCEEDED, port.mapStatus("CONFIRMED"))
    }

    @Test
    fun `mapStatus - CANCELED is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("CANCELED"))
    }

    @Test
    fun `mapStatus - REVERSED is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("REVERSED"))
    }

    @Test
    fun `mapStatus - REVERSING is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("REVERSING"))
    }

    @Test
    fun `mapStatus - REJECTED is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("REJECTED"))
    }

    @Test
    fun `mapStatus - AUTH_FAIL is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("AUTH_FAIL"))
    }

    @Test
    fun `mapStatus - DEADLINE_EXPIRED is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("DEADLINE_EXPIRED"))
    }

    @Test
    fun `mapStatus - REFUNDED is CANCELED`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.CANCELED, port.mapStatus("REFUNDED"))
    }

    @Test
    fun `mapStatus - PARTIAL_REFUNDED is SUCCEEDED (payment alive)`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.SUCCEEDED, port.mapStatus("PARTIAL_REFUNDED"))
    }

    @Test
    fun `mapStatus - PARTIAL_REVERSED is SUCCEEDED (payment alive)`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.SUCCEEDED, port.mapStatus("PARTIAL_REVERSED"))
    }

    @Test
    fun `mapStatus - null is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus(null))
    }

    @Test
    fun `mapStatus - unknown status is PENDING`() {
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("SOMETHING_NEW"))
    }

    @Test
    fun `TBankCardInfo parses pan last4`() {
        val card = TBankCardInfo(
            cardId = "12345",
            pan = "220138******0013",
            expDate = "1230",
            rebillId = "rebill-1",
            status = "A",
        )
        assertEquals("0013", card.last4)
        assertEquals(12, card.expiryMonth)
        assertEquals(2030, card.expiryYear)
    }

    @Test
    fun `TBankCardInfo handles short expDate`() {
        val card = TBankCardInfo(
            cardId = "1", pan = "****4242", expDate = "0125",
            rebillId = null, status = "A",
        )
        assertEquals("4242", card.last4)
        assertEquals(1, card.expiryMonth)
        assertEquals(2025, card.expiryYear)
    }

    @Test
    fun `OperationContext covers all scenarios`() {
        // Verify all enum values exist
        assertEquals(6, OperationContext.entries.size)
        assertNotNull(OperationContext.STANDARD)
        assertNotNull(OperationContext.FIRST_CARD_SAVE)
        assertNotNull(OperationContext.RETURNING_CUSTOMER)
        assertNotNull(OperationContext.RECURRING)
        assertNotNull(OperationContext.DELAYED_CHARGE)
        assertNotNull(OperationContext.NO_SHOW)
    }

    private fun createPort(): TBankPaymentProviderPort {
        val restClient = org.springframework.web.client.RestClient.builder()
            .baseUrl("http://localhost:1") // Won't be used in mapStatus tests
            .build()
        val customerService = TBankCustomerService(props, signer, restClient)
        val apiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        return TBankPaymentProviderPort(props, signer, customerService, apiMetrics)
    }
}
