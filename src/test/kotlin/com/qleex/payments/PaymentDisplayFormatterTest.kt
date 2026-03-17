package com.qleex.payments

import com.qleex.payments.PaymentDisplayFormatter.PaymentLineContext
import com.qleex.payments.enums.PaymentMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PaymentDisplayFormatterTest {

    @Test
    fun `formatRub zero kopecks`() {
        assertEquals("0₽", PaymentDisplayFormatter.formatRub(0))
    }

    @Test
    fun `formatRub 100 kopecks is 1 rub`() {
        assertEquals("1₽", PaymentDisplayFormatter.formatRub(100))
    }

    @Test
    fun `formatRub 1000 rubles with space separator`() {
        // 100_000 kopecks = 1000 rub, formatted as "1 000₽" (non-breaking space)
        val result = PaymentDisplayFormatter.formatRub(100_000)
        assertEquals("1\u00A0000₽", result)
    }

    @Test
    fun `formatRub 2000 rubles`() {
        val result = PaymentDisplayFormatter.formatRub(200_000)
        assertEquals("2\u00A0000₽", result)
    }

    @Test
    fun `formatRub 999 rubles no separator`() {
        assertEquals("999₽", PaymentDisplayFormatter.formatRub(99_900))
    }

    @Test
    fun `formatPaymentLine FULL_CARD PRE_VISIT includes post-visit note`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(200_000, PaymentMode.FULL_CARD)
        assertEquals("💳 2\u00A0000₽ (списание после визита)", result)
    }

    @Test
    fun `formatPaymentLine FULL_CARD POST_VISIT plain amount`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(
            200_000, PaymentMode.FULL_CARD, context = PaymentLineContext.POST_VISIT
        )
        assertEquals("💳 2\u00A0000₽", result)
    }

    @Test
    fun `formatPaymentLine FULL_CARD LATE_CANCEL_OR_NO_SHOW shows retained deposit`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(
            200_000, PaymentMode.FULL_CARD, context = PaymentLineContext.LATE_CANCEL_OR_NO_SHOW
        )
        // 20% of 200_000 = 40_000 (400₽)
        assertEquals("💳 400₽ удержан", result)
    }

    @Test
    fun `formatPaymentLine FULL_CARD LATE_CANCEL_OR_NO_SHOW custom 30 percent`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(
            200_000, PaymentMode.FULL_CARD, depositPercent = 30, context = PaymentLineContext.LATE_CANCEL_OR_NO_SHOW
        )
        // 30% of 200_000 = 60_000 (600₽)
        assertEquals("💳 600₽ удержан", result)
    }

    @Test
    fun `formatPaymentLine DEPOSIT_PLUS_CASH unchanged across all contexts`() {
        val expected = "💳 400₽ + 💵 1\u00A0600₽"
        for (ctx in PaymentLineContext.entries) {
            val result = PaymentDisplayFormatter.formatPaymentLine(
                200_000, PaymentMode.DEPOSIT_PLUS_CASH, context = ctx
            )
            assertEquals(expected, result, "Failed for context $ctx")
        }
    }

    @Test
    fun `formatPaymentLine DEPOSIT_PLUS_CASH default 20 percent`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(200_000, PaymentMode.DEPOSIT_PLUS_CASH)
        // 20% of 200_000 = 40_000 (400₽), cash = 160_000 (1600₽)
        assertEquals("💳 400₽ + 💵 1\u00A0600₽", result)
    }

    @Test
    fun `formatPaymentLine DEPOSIT_PLUS_CASH custom percent`() {
        val result = PaymentDisplayFormatter.formatPaymentLine(200_000, PaymentMode.DEPOSIT_PLUS_CASH, 30)
        // 30% of 200_000 = 60_000 (600₽), cash = 140_000 (1400₽)
        assertEquals("💳 600₽ + 💵 1\u00A0400₽", result)
    }

    @Test
    fun `formatPaymentLine null depositPercent falls back to 20`() {
        val withNull = PaymentDisplayFormatter.formatPaymentLine(200_000, PaymentMode.DEPOSIT_PLUS_CASH, null)
        val withExplicit = PaymentDisplayFormatter.formatPaymentLine(200_000, PaymentMode.DEPOSIT_PLUS_CASH, 20)
        assertEquals(withExplicit, withNull)
    }

    @Test
    fun `formatPaymentLine null mode returns null`() {
        assertNull(PaymentDisplayFormatter.formatPaymentLine(200_000, null))
    }

    @Test
    fun `formatPaymentLine zero price returns null`() {
        assertNull(PaymentDisplayFormatter.formatPaymentLine(0, PaymentMode.FULL_CARD))
    }

    @Test
    fun `priceSuffix positive price`() {
        val result = PaymentDisplayFormatter.priceSuffix(200_000)
        assertEquals(" · 2\u00A0000₽", result)
    }

    @Test
    fun `priceSuffix zero price returns empty`() {
        assertEquals("", PaymentDisplayFormatter.priceSuffix(0))
    }
}
