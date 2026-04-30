package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject

interface PaymentProviderPort {
    fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse
    /**
     * Подтвердить двухстадийный платёж (T-Bank Confirm).
     * @param receipt 54-ФЗ чек. Для Confirm priority над Init-Receipt по T-Bank спеке.
     *                null → пробивается Init-Receipt (если был).
     */
    fun capturePayment(
        externalId: String,
        amountKopecks: Long? = null,
        idempotencyKey: String? = null,
        receipt: Receipt? = null,
    ): CaptureResult
    fun cancelPayment(externalId: String, idempotencyKey: String? = null): CancelResult
    fun refundPayment(request: RefundRequest): RefundResponse
    fun getPaymentStatus(externalId: String): ProviderPaymentStatus
    fun getPaymentDetails(externalId: String): ProviderPaymentDetails
    fun getRefundDetails(refundId: String): ProviderRefundDetails
    fun bindCard(request: BindCardRequest): BindCardResponse
    fun getPaymentMethodDetails(paymentMethodId: String): ProviderPaymentMethodDetails

    /**
     * Отправить закрывающий чек (T-Bank /v2/SendClosingReceipt).
     *
     * Обязательно по 54-ФЗ когда Init-Receipt содержал PaymentMethod=`prepayment`/`full_prepayment`/`advance`
     * (наш случай — DEPOSIT). Вызывается когда услуга оказана (booking COMPLETED).
     *
     * Default-поведение в Receipt — все Items с PaymentMethod=`full_payment`.
     * Возвращает true при успехе, false если провайдер не поддерживает (stub).
     *
     * Source: https://developer.tbank.ru/eacq/api/send-closing-receipt
     */
    fun sendClosingReceipt(externalId: String, receipt: Receipt): Boolean = false
}
