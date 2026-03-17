package com.qleex.payments.payout

import com.qleex.payments.payout.dto.UpdatePayoutSettingsDto
import com.qleex.payments.enums.PayoutMethod
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PayoutSettingsTest {

    @Test
    fun `maskCard returns last 4 digits`() {
        assertEquals("**** **** **** 5678", PayoutService.maskCard("1234567890125678"))
    }

    @Test
    fun `maskCard handles short input`() {
        assertEquals("****", PayoutService.maskCard("12"))
    }

    @Test
    fun `maskAccount returns last 4 digits`() {
        assertEquals("****...7890", PayoutService.maskAccount("12345678901234567890"))
    }

    @Test
    fun `maskAccount handles short input`() {
        assertEquals("****", PayoutService.maskAccount("12"))
    }

    @Test
    fun `maskPhone masks middle`() {
        assertEquals("+7***...90", PayoutService.maskPhone("+79001234590"))
    }

    @Test
    fun `maskPhone handles short input`() {
        assertEquals("+7***", PayoutService.maskPhone("+7"))
    }

    @Test
    fun `maskInn masks middle`() {
        assertEquals("12****56", PayoutService.maskInn("12345656"))
    }

    @Test
    fun `maskInn 12 digits`() {
        assertEquals("12********12", PayoutService.maskInn("123456789012"))
    }

    @Test
    fun `maskInn handles short input`() {
        assertEquals("****", PayoutService.maskInn("12"))
    }

    @Test
    fun `StubPayoutProvider IMMEDIATE_SUCCESS returns SUCCEEDED`() {
        val provider = StubPayoutProvider(StubPayoutMode.IMMEDIATE_SUCCESS)
        val response = provider.submitPayout(
            SubmitPayoutRequest(
                operationKey = "test_key",
                amountKopecks = 100000,
                recipientCard = "1234567890123456",
                recipientAccount = null,
                recipientBik = null,
                recipientPhone = null,
                recipientInn = null,
                flowType = com.qleex.payments.payout.enums.PayoutFlowType.BANK_TRANSFER,
                description = "Test payout",
            ),
        )
        assertEquals(ProviderPayoutStatus.SUCCEEDED, response.status)
        assertNotNull(response.providerPayoutId)
    }

    @Test
    fun `StubPayoutProvider DELAYED_PROCESSING returns PROCESSING then SUCCEEDED`() {
        val provider = StubPayoutProvider(StubPayoutMode.DELAYED_PROCESSING)
        val response = provider.submitPayout(
            SubmitPayoutRequest(
                operationKey = "test_key",
                amountKopecks = 100000,
                recipientCard = null,
                recipientAccount = null,
                recipientBik = null,
                recipientPhone = null,
                recipientInn = null,
                flowType = com.qleex.payments.payout.enums.PayoutFlowType.BANK_TRANSFER,
                description = "Test payout",
            ),
        )
        assertEquals(ProviderPayoutStatus.PROCESSING, response.status)

        // First poll: still PROCESSING
        val status1 = provider.getOperationStatus(response.providerPayoutId)
        assertEquals(ProviderPayoutStatus.PROCESSING, status1.status)

        // Second poll: SUCCEEDED
        val status2 = provider.getOperationStatus(response.providerPayoutId)
        assertEquals(ProviderPayoutStatus.SUCCEEDED, status2.status)
    }

    @Test
    fun `StubPayoutProvider ALWAYS_FAIL returns FAILED`() {
        val provider = StubPayoutProvider(StubPayoutMode.ALWAYS_FAIL)
        val response = provider.submitPayout(
            SubmitPayoutRequest(
                operationKey = "test_key",
                amountKopecks = 100000,
                recipientCard = null,
                recipientAccount = null,
                recipientBik = null,
                recipientPhone = null,
                recipientInn = null,
                flowType = com.qleex.payments.payout.enums.PayoutFlowType.BANK_TRANSFER,
                description = "Test payout",
            ),
        )
        assertEquals(ProviderPayoutStatus.FAILED, response.status)
    }

    @Test
    fun `PayoutEncryptionService passthrough when no key configured`() {
        val service = PayoutEncryptionService("")
        assertEquals("plain_text", service.encrypt("plain_text"))
        assertEquals("plain_text", service.decrypt("plain_text"))
        assertFalse(service.isConfigured)
    }
}
