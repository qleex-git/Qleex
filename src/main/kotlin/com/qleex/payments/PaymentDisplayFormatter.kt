package com.qleex.payments

import com.qleex.payments.enums.PaymentMode
import java.util.Locale

object PaymentDisplayFormatter {

    /**
     * Контекст уведомления для форматирования платёжной строки.
     * Влияет только на FULL_CARD — для DEPOSIT_PLUS_CASH вывод одинаковый.
     */
    enum class PaymentLineContext {
        /** До визита: новая запись, подтверждение, напоминание */
        PRE_VISIT,

        /** После визита: завершена, деньги списаны */
        POST_VISIT,

        /**
         * Поздняя отмена или неявка: показывает УДЕРЖАННУЮ часть (deposit portion).
         * Для FULL_CARD: "💳 400₽ удержан" (не полную авторизованную сумму).
         */
        LATE_CANCEL_OR_NO_SHOW,
    }

    /** "2 000₽" — с пробелом-разделителем тысяч */
    fun formatRub(kopecks: Long): String {
        val rub = kopecks / 100
        return "${String.format(Locale.US, "%,d", rub).replace(',', '\u00A0')}₽"
    }

    /** Telegram: context-aware payment line. null если данных нет. */
    fun formatPaymentLine(
        priceKopecks: Long,
        paymentMode: PaymentMode?,
        depositPercent: Int? = null,
        context: PaymentLineContext = PaymentLineContext.PRE_VISIT,
    ): String? {
        if (paymentMode == null || priceKopecks <= 0L) return null
        return when (paymentMode) {
            PaymentMode.FULL_CARD -> when (context) {
                PaymentLineContext.PRE_VISIT ->
                    "💳 ${formatRub(priceKopecks)} (списание после визита)"
                PaymentLineContext.POST_VISIT ->
                    "💳 ${formatRub(priceKopecks)}"
                PaymentLineContext.LATE_CANCEL_OR_NO_SHOW ->
                    "💳 ${retainedDepositRub(priceKopecks, depositPercent)} удержан"
            }
            PaymentMode.DEPOSIT_PLUS_CASH -> {
                val pct = depositPercent ?: 20
                val depositKopecks = priceKopecks * pct / 100
                val cashKopecks = priceKopecks - depositKopecks
                "💳 ${formatRub(depositKopecks)} + 💵 ${formatRub(cashKopecks)}"
            }
        }
    }

    /** Inbox: " · 2 000₽" или "" если данных нет */
    fun priceSuffix(priceKopecks: Long): String =
        if (priceKopecks > 0L) " · ${formatRub(priceKopecks)}" else ""

    private fun retainedDepositRub(priceKopecks: Long, depositPercent: Int?): String {
        val pct = depositPercent ?: 20
        return formatRub(priceKopecks * pct / 100)
    }
}
