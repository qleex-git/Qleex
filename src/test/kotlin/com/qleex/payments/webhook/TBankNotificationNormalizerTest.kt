package com.qleex.payments.webhook

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TBankNotificationNormalizerTest {

    private val meterRegistry = SimpleMeterRegistry()
    private val normalizer = TBankNotificationNormalizer(meterRegistry)

    @Test
    fun `normalize parses all fields from AUTHORIZED notification`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "OrderId" to "21090",
            "Success" to true,
            "Status" to "AUTHORIZED",
            "PaymentId" to 10063,
            "ErrorCode" to "0",
            "Amount" to 100000,
            "CardId" to 987654L,
            "Pan" to "220138******0013",
            "ExpDate" to "1230",
            "RebillId" to "rebill-12345",
            "Token" to "abc123",
        )

        val payload = normalizer.normalize(fields)!!

        assertEquals("TinkoffBankTest", payload.terminalKey)
        assertEquals("21090", payload.orderId)
        assertTrue(payload.success)
        assertEquals("AUTHORIZED", payload.status)
        assertEquals(10063L, payload.paymentId)
        assertEquals("0", payload.errorCode)
        assertEquals(100000, payload.amount)
        assertEquals(987654L, payload.cardId)
        assertEquals("220138******0013", payload.pan)
        assertEquals("1230", payload.expDate)
        assertEquals("rebill-12345", payload.rebillId)
        assertEquals("abc123", payload.token)
        assertNull(payload.data)
    }

    @Test
    fun `normalize handles string PaymentId`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "PaymentId" to "12345",
            "Status" to "CONFIRMED",
        )

        val payload = normalizer.normalize(fields)!!
        assertEquals(12345L, payload.paymentId)
    }

    @Test
    fun `normalize parses Data map`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "PaymentId" to 100,
            "Status" to "AUTHORIZED",
            "Data" to mapOf("booking_id" to "uuid-123", "payment_role" to "DEPOSIT"),
        )

        val payload = normalizer.normalize(fields)!!
        assertEquals("uuid-123", payload.data!!["booking_id"])
        assertEquals("DEPOSIT", payload.data!!["payment_role"])
    }

    @Test
    fun `normalize returns null when TerminalKey is missing`() {
        val fields = mapOf<String, Any?>(
            "PaymentId" to 100,
            "Status" to "AUTHORIZED",
        )
        assertNull(normalizer.normalize(fields))
    }

    @Test
    fun `normalize returns null when PaymentId is missing`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "Status" to "AUTHORIZED",
        )
        assertNull(normalizer.normalize(fields))
    }

    @Test
    fun `normalize returns null when Status is missing`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "PaymentId" to 100,
        )
        assertNull(normalizer.normalize(fields))
    }

    @Test
    fun `normalize returns null when PaymentId is not a number`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "PaymentId" to "not-a-number",
            "Status" to "AUTHORIZED",
        )
        assertNull(normalizer.normalize(fields))
    }

    @Test
    fun `normalize handles missing optional fields`() {
        val fields = mapOf<String, Any?>(
            "TerminalKey" to "Test",
            "PaymentId" to 100,
            "Status" to "CONFIRMED",
            "Amount" to 5000,
        )

        val payload = normalizer.normalize(fields)!!
        assertNull(payload.cardId)
        assertNull(payload.pan)
        assertNull(payload.expDate)
        assertNull(payload.rebillId)
        assertNull(payload.token)
        assertNull(payload.data)
        assertFalse(payload.success)
        assertEquals("", payload.errorCode)
        assertEquals("", payload.orderId)
    }

    @Test
    fun `mapEventType maps all T-Bank statuses correctly`() {
        assertEquals("tbank.authorized", normalizer.mapEventType("AUTHORIZED"))
        assertEquals("tbank.confirmed", normalizer.mapEventType("CONFIRMED"))
        assertEquals("tbank.canceled", normalizer.mapEventType("CANCELED"))
        assertEquals("tbank.canceled", normalizer.mapEventType("REVERSED"))
        assertEquals("tbank.canceled", normalizer.mapEventType("REVERSING"))
        assertEquals("tbank.canceled", normalizer.mapEventType("REJECTED"))
        assertEquals("tbank.canceled", normalizer.mapEventType("AUTH_FAIL"))
        assertEquals("tbank.canceled", normalizer.mapEventType("DEADLINE_EXPIRED"))
        // Audit-2026-05-09 Phase 4 (VB1 BLOCKER): ATTEMPTS_EXPIRED is a
        // documented terminal T-Bank status (3DS / CVV attempts exhausted)
        // that previously fell through to "tbank.unknown" + warn-counter,
        // leaving Booking stuck in PENDING. Now explicitly routed to canceled.
        assertEquals("tbank.canceled", normalizer.mapEventType("ATTEMPTS_EXPIRED"))
        assertEquals("tbank.refunded", normalizer.mapEventType("REFUNDED"))
        assertEquals("tbank.partial_refunded", normalizer.mapEventType("PARTIAL_REFUNDED"))
        // Phase 4 (audit-2026-05-09): PARTIAL_REVERSED is NOT in T-Bank's
        // documented status set (developer.tbank.ru/eacq/api). Previously
        // silently aliased to "tbank.partial_refunded" — risky because
        // semantics may differ. Now falls through to "tbank.unknown" +
        // warn-counter — the correct safety net for an undocumented status.
        assertEquals("tbank.unknown", normalizer.mapEventType("PARTIAL_REVERSED"))
    }

    @Test
    fun `mapEventType handles intermediate statuses`() {
        assertEquals("tbank.new", normalizer.mapEventType("NEW"))
        assertEquals("tbank.form_showed", normalizer.mapEventType("FORM_SHOWED"))
        assertEquals("tbank.authorizing", normalizer.mapEventType("AUTHORIZING"))
        assertEquals("tbank.3ds_checking", normalizer.mapEventType("3DS_CHECKING"))
    }

    @Test
    fun `mapEventType returns tbank_unknown for garbage input`() {
        assertEquals("tbank.unknown", normalizer.mapEventType("<script>alert(1)</script>"))
        assertEquals("tbank.unknown", normalizer.mapEventType("'; DROP TABLE payments; --"))
        assertEquals("tbank.unknown", normalizer.mapEventType("TOTALLY_FAKE_STATUS"))
    }

    @Test
    fun `mapEventType returns tbank_unknown for empty string`() {
        assertEquals("tbank.unknown", normalizer.mapEventType(""))
    }

    @Test
    fun `mapEventType increments metric for unknown status`() {
        val before = meterRegistry.counter("webhook.unknown_tbank_status").count()
        normalizer.mapEventType("UNKNOWN_STATUS_XYZ")
        assertEquals(before + 1, meterRegistry.counter("webhook.unknown_tbank_status").count())
    }

    @Test
    fun `mapEventType is case sensitive — lowercase known status maps to unknown`() {
        // T-Bank sends statuses in UPPERCASE — lowercase should not match
        assertEquals("tbank.unknown", normalizer.mapEventType("authorized"))
        assertEquals("tbank.unknown", normalizer.mapEventType("confirmed"))
    }
}
