package com.qleex.payments

import com.qleex.payments.enums.PaymentMode
import java.util.Locale

object PaymentDisplayFormatter {
    /** "2 000₽" — с пробелом-разделителем тысяч */
    fun formatRub(kopecks: Int): String {
        val rub = kopecks / 100
        return "${String.format(Locale.US, "%,d", rub).replace(',', '\u00A0')}₽"
    }

    /** Telegram: "💳 2 000₽" или "💳 400₽ + 💵 1 600₽". null если данных нет. */
    fun formatPaymentLine(
        priceKopecks: Int,
        paymentMode: PaymentMode?,
        depositPercent: Int? = null,
    ): String? {
        if (paymentMode == null || priceKopecks <= 0) return null
        return when (paymentMode) {
            PaymentMode.FULL_CARD -> "💳 ${formatRub(priceKopecks)}"
            PaymentMode.DEPOSIT_PLUS_CASH -> {
                val pct = depositPercent ?: 20
                val depositKopecks = priceKopecks * pct / 100
                val cashKopecks = priceKopecks - depositKopecks
                "💳 ${formatRub(depositKopecks)} + 💵 ${formatRub(cashKopecks)}"
            }
        }
    }

    /** Inbox: " · 2 000₽" или "" если данных нет */
    fun priceSuffix(priceKopecks: Int): String =
        if (priceKopecks > 0) " · ${formatRub(priceKopecks)}" else ""
}
