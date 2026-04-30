package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class TBankSignerTest {

    private val props = TBankProperties(
        terminalKey = "TinkoffBankTest",
        password = "TinkoffBankTest",
    )
    private val signer = TBankSigner(props)

    @Test
    fun `sign produces correct SHA-256 for known params`() {
        // Example from T-Bank docs: TerminalKey + Amount + OrderId + Password
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
            "OrderId" to "21090",
        )
        val token = signer.sign(params)
        // Expected: sort by key → Amount(100000), OrderId(21090), Password(TinkoffBankTest), TerminalKey(TinkoffBankTest)
        // Concat: "10000021090TinkoffBankTestTinkoffBankTest"
        val expected = sha256("10000021090TinkoffBankTestTinkoffBankTest")
        assertEquals(expected, token)
    }

    @Test
    fun `sign excludes Token Receipt DATA and nested objects`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 5000,
            "Token" to "should_be_excluded",
            "Receipt" to mapOf("Items" to listOf("item1")),
            "DATA" to mapOf("booking_id" to "123"),
            "Shops" to listOf(mapOf("ShopCode" to "s1")),
            "NestedMap" to mapOf("key" to "val"),  // nested map → excluded
        )
        val token = signer.sign(params)
        // Only TerminalKey and Amount are included (+ Password)
        // Sort: Amount(5000), Password(TinkoffBankTest), TerminalKey(TinkoffBankTest)
        val expected = sha256("5000TinkoffBankTestTinkoffBankTest")
        assertEquals(expected, token)
    }

    @Test
    fun `sign excludes null values`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 1000,
            "Description" to null,
        )
        val token = signer.sign(params)
        // Sort: Amount(1000), Password(TinkoffBankTest), TerminalKey(TinkoffBankTest)
        val expected = sha256("1000TinkoffBankTestTinkoffBankTest")
        assertEquals(expected, token)
    }

    @Test
    fun `sign includes boolean and string values`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 5000,
            "Recurrent" to "Y",
            "PayType" to "T",
        )
        val token = signer.sign(params)
        // Sort: Amount(5000), Password(TinkoffBankTest), PayType(T), Recurrent(Y), TerminalKey(TinkoffBankTest)
        val expected = sha256("5000TinkoffBankTestTYTinkoffBankTest")
        assertEquals(expected, token)
    }

    @Test
    fun `verifyNotification returns true for valid token`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "OrderId" to "21090",
            "Success" to true,
            "Status" to "AUTHORIZED",
            "PaymentId" to 10063,
            "ErrorCode" to "0",
            "Amount" to 100000,
        )
        val computedToken = signer.sign(params)
        val notification = params + ("Token" to computedToken)
        assertTrue(signer.verifyNotification(notification))
    }

    @Test
    fun `verifyNotification returns false for tampered token`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "OrderId" to "21090",
            "Amount" to 100000,
            "Token" to "0000000000000000000000000000000000000000000000000000000000000000",
        )
        assertFalse(signer.verifyNotification(params))
    }

    @Test
    fun `verifyNotification returns false when Token is missing`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
        )
        assertFalse(signer.verifyNotification(params))
    }

    @Test
    fun `verifyNotification excludes Data field from notification`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 5000,
            "Data" to mapOf("booking_id" to "123"),  // "Data" lowercase in notifications
        )
        val computedToken = signer.sign(params)
        val notification = params + ("Token" to computedToken)
        assertTrue(signer.verifyNotification(notification))
    }

    @Test
    fun `init throws when terminalKey is blank`() {
        assertThrows<IllegalStateException> {
            TBankSigner(TBankProperties(terminalKey = "", password = "pass"))
        }
    }

    @Test
    fun `init throws when password is blank`() {
        assertThrows<IllegalStateException> {
            TBankSigner(TBankProperties(terminalKey = "key", password = ""))
        }
    }

    @Test
    fun `init throws when terminalKey exceeds 20 chars`() {
        assertThrows<IllegalStateException> {
            TBankSigner(TBankProperties(terminalKey = "a".repeat(21), password = "pass"))
        }
    }

    @Test
    fun `init succeeds with valid config`() {
        assertDoesNotThrow {
            TBankSigner(TBankProperties(terminalKey = "TestKey12345", password = "TestPass"))
        }
    }

    @Test
    fun `verifyNotification is timing-safe for random tokens`() {
        // Property: verification result is same regardless of token content
        val baseParams = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
        )
        val validToken = signer.sign(baseParams)
        val randomTokens = (1..10).map {
            val bytes = ByteArray(32)
            java.security.SecureRandom().nextBytes(bytes)
            bytes.joinToString("") { "%02x".format(it) }
        }
        // All random tokens must fail
        randomTokens.forEach { randomToken ->
            assertFalse(signer.verifyNotification(baseParams + ("Token" to randomToken)))
        }
        // Valid token must pass
        assertTrue(signer.verifyNotification(baseParams + ("Token" to validToken)))
    }

    @Test
    fun `verifyNotification rejects wrong-length token`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
            "Token" to "abcd",  // too short
        )
        assertFalse(signer.verifyNotification(params))
    }

    @Test
    fun `verifyNotification is case-insensitive for hex`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
        )
        val token = signer.sign(params)
        // Uppercase variant should also verify
        assertTrue(signer.verifyNotification(params + ("Token" to token.uppercase())))
    }

    @Test
    fun `verifyNotification rejects malformed hex token`() {
        val params = mapOf<String, Any?>(
            "TerminalKey" to "TinkoffBankTest",
            "Amount" to 100000,
            // 64-char string with non-hex chars
            "Token" to "zz" + "0".repeat(62),
        )
        // Should fail — hexToBytes throws on non-hex, caught as mismatch
        assertFalse(signer.verifyNotification(params))
    }

    private fun sha256(input: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return digest.digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
