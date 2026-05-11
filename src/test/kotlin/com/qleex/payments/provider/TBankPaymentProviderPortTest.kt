package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptTaxation
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Clock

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
    fun `mapStatus - PARTIAL_REVERSED falls through to PENDING (undocumented T-Bank status)`() {
        // PARTIAL_REVERSED is NOT in T-Bank's documented status set
        // (verified 2026-04 against developer.tbank.ru/eacq/api).
        // If it ever appears, fall through to PENDING — safe default
        // (won't auto-mark payment as terminal). Previous mapping to
        // SUCCEEDED was speculative and removed in W3.9 audit pass.
        val port = createPort()
        assertEquals(ProviderPaymentStatus.PENDING, port.mapStatus("PARTIAL_REVERSED"))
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

    // ── 54-ФЗ Receipt wire-format ──

    @Test
    fun `buildReceiptMap with email only writes Email + Taxation + Items`() {
        val port = createPort()
        val receipt = com.qleex.payments.fiscal.Receipt(
            email = "client@example.com",
            phone = null,
            taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
            items = listOf(
                com.qleex.payments.fiscal.ReceiptItem(
                    name = "Депозит: маникюр",
                    priceKopecks = 50_000L,
                    quantity = 1,
                    tax = com.qleex.payments.fiscal.ReceiptTaxRate.NONE,
                    paymentMethod = com.qleex.payments.fiscal.ReceiptPaymentMethod.PREPAYMENT,
                    paymentObject = com.qleex.payments.fiscal.ReceiptPaymentObject.PAYMENT,
                ),
            ),
        )
        val map = port.buildReceiptMap(receipt)
        assertEquals("client@example.com", map["Email"])
        assertNull(map["Phone"])
        assertEquals("usn_income", map["Taxation"])
        @Suppress("UNCHECKED_CAST")
        val items = map["Items"] as List<Map<String, Any?>>
        assertEquals(1, items.size)
        with(items[0]) {
            assertEquals("Депозит: маникюр", get("Name"))
            assertEquals(50_000L, get("Price"))
            // Quantity now serialised as BigDecimal scale=3 ("1.000")
            // to match T-Bank's documented decimal contract; previously
            // an Int (`1`) which T-Bank coerced but spec-lints would
            // flag.
            assertEquals(java.math.BigDecimal("1.000"), get("Quantity"))
            assertEquals(50_000L, get("Amount"))
            assertEquals("none", get("Tax"))
            assertEquals("prepayment", get("PaymentMethod"))
            assertEquals("payment", get("PaymentObject"))
        }
    }

    @Test
    fun `buildReceiptMap with phone uses Phone field in T-Bank format`() {
        val port = createPort()
        val receipt = com.qleex.payments.fiscal.Receipt(
            email = null,
            phone = "+79991234567",
            taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
            items = listOf(
                com.qleex.payments.fiscal.ReceiptItem(
                    name = "Чаевые мастеру",
                    priceKopecks = 10_000L,
                ),
            ),
        )
        val map = port.buildReceiptMap(receipt)
        assertEquals("+79991234567", map["Phone"])
        assertNull(map["Email"])
    }

    @Test
    fun `buildReceiptMap honours props taxation over receipt taxation`() {
        val customProps = props.copy(taxation = com.qleex.payments.fiscal.ReceiptTaxation.PATENT)
        val customSigner = TBankSigner(customProps)
        val customMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(
            io.micrometer.core.instrument.simple.SimpleMeterRegistry()
        )
        val customCustomer = TBankCustomerService(
            customProps, customSigner,
            org.springframework.web.client.RestClient.builder().baseUrl("http://localhost:1").build(),
        )
        val port = TBankPaymentProviderPort(customProps, customSigner, customCustomer, customMetrics, Clock.systemUTC())
        val receipt = com.qleex.payments.fiscal.Receipt(
            phone = "+79991234567",
            // receipt запрашивает OSN, но properties выставлены в patent — приоритет у properties.
            taxation = com.qleex.payments.fiscal.ReceiptTaxation.OSN,
            items = listOf(
                com.qleex.payments.fiscal.ReceiptItem(name = "Услуга", priceKopecks = 10_000L),
            ),
        )
        val map = port.buildReceiptMap(receipt)
        assertEquals("patent", map["Taxation"])
    }

    @Test
    fun `buildReceiptMap sanitizes control chars and HTML metachars in Name`() {
        val port = createPort()
        val maliciousName = "Услуга\n<script>alert(1)</script>\r\t\"' "
        val receipt = com.qleex.payments.fiscal.Receipt(
            phone = "+79991234567",
            taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
            items = listOf(
                com.qleex.payments.fiscal.ReceiptItem(name = maliciousName, priceKopecks = 1_000L),
            ),
        )
        val map = port.buildReceiptMap(receipt)

        @Suppress("UNCHECKED_CAST")
        val items = map["Items"] as List<Map<String, Any?>>
        val name = items[0]["Name"] as String
        assertFalse(name.contains("<"), "< should be stripped")
        assertFalse(name.contains(">"), "> should be stripped")
        assertFalse(name.contains("\n"), "newline should be stripped")
        assertFalse(name.contains("\r"), "CR should be stripped")
        assertFalse(name.contains("\t"), "tab should be stripped")
        assertFalse(name.contains("\""), "double-quote should be stripped")
        assertFalse(name.contains("'"), "single-quote should be stripped")
        assertTrue(name.contains("Услуга"), "legit content kept: name=$name")
    }

    @Test
    fun `Receipt requires at least email or phone`() {
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.Receipt(
                email = null,
                phone = null,
                taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
                items = listOf(
                    com.qleex.payments.fiscal.ReceiptItem(name = "x", priceKopecks = 1L),
                ),
            )
        }
    }

    @Test
    fun `Receipt rejects empty items`() {
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.Receipt(
                phone = "+79991234567",
                taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
                items = emptyList(),
            )
        }
    }

    @Test
    fun `Receipt rejects more than 100 items`() {
        val tooManyItems = (1..101).map {
            com.qleex.payments.fiscal.ReceiptItem(name = "item-$it", priceKopecks = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.Receipt(
                phone = "+79991234567",
                taxation = com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME,
                items = tooManyItems,
            )
        }
    }

    @Test
    fun `ReceiptItem rejects name longer than 128 chars`() {
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.ReceiptItem(
                name = "x".repeat(129),
                priceKopecks = 1L,
            )
        }
    }

    @Test
    fun `ReceiptItem rejects non-positive price and quantity`() {
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.ReceiptItem(name = "x", priceKopecks = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.qleex.payments.fiscal.ReceiptItem(name = "x", priceKopecks = 100L, quantity = 0)
        }
    }

    @Test
    fun `Tax wire values match T-Bank API spec`() {
        // Source: https://developer.tbank.ru/eacq/api/init (verified 2026-04)
        assertEquals("none", com.qleex.payments.fiscal.ReceiptTaxRate.NONE.wireValue)
        assertEquals("vat0", com.qleex.payments.fiscal.ReceiptTaxRate.VAT0.wireValue)
        assertEquals("vat10", com.qleex.payments.fiscal.ReceiptTaxRate.VAT10.wireValue)
        assertEquals("vat22", com.qleex.payments.fiscal.ReceiptTaxRate.VAT22.wireValue)
        assertEquals("vat110", com.qleex.payments.fiscal.ReceiptTaxRate.VAT110.wireValue)
        assertEquals("vat122", com.qleex.payments.fiscal.ReceiptTaxRate.VAT122.wireValue)
    }

    @Test
    fun `Taxation wire values match T-Bank API spec`() {
        assertEquals("osn", com.qleex.payments.fiscal.ReceiptTaxation.OSN.wireValue)
        assertEquals("usn_income", com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME.wireValue)
        assertEquals("usn_income_outcome", com.qleex.payments.fiscal.ReceiptTaxation.USN_INCOME_OUTCOME.wireValue)
        assertEquals("patent", com.qleex.payments.fiscal.ReceiptTaxation.PATENT.wireValue)
        assertEquals("esn", com.qleex.payments.fiscal.ReceiptTaxation.ESN.wireValue)
    }

    @Test
    fun `Taxation does not include ENVD (отменён, отсутствует в T-Bank API)`() {
        assertFalse(
            com.qleex.payments.fiscal.ReceiptTaxation.entries.any { it.wireValue == "envd" },
            "ENVD не должен присутствовать в enum (T-Bank API его не принимает)",
        )
    }

    @Test
    fun `PaymentMethod wire values match T-Bank API spec`() {
        assertEquals("full_prepayment", com.qleex.payments.fiscal.ReceiptPaymentMethod.FULL_PREPAYMENT.wireValue)
        assertEquals("prepayment", com.qleex.payments.fiscal.ReceiptPaymentMethod.PREPAYMENT.wireValue)
        assertEquals("advance", com.qleex.payments.fiscal.ReceiptPaymentMethod.ADVANCE.wireValue)
        assertEquals("full_payment", com.qleex.payments.fiscal.ReceiptPaymentMethod.FULL_PAYMENT.wireValue)
        assertEquals("partial_payment", com.qleex.payments.fiscal.ReceiptPaymentMethod.PARTIAL_PAYMENT.wireValue)
        assertEquals("credit", com.qleex.payments.fiscal.ReceiptPaymentMethod.CREDIT.wireValue)
        assertEquals("credit_payment", com.qleex.payments.fiscal.ReceiptPaymentMethod.CREDIT_PAYMENT.wireValue)
    }

    private fun createPort(): TBankPaymentProviderPort {
        val restClient = org.springframework.web.client.RestClient.builder()
            .baseUrl("http://localhost:1") // Won't be used in mapStatus tests
            .build()
        val customerService = TBankCustomerService(props, signer, restClient)
        val apiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(io.micrometer.core.instrument.simple.SimpleMeterRegistry())
        return TBankPaymentProviderPort(props, signer, customerService, apiMetrics, Clock.systemUTC())
    }
}
