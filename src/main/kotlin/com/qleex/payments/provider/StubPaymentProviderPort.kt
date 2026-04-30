package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class StubPaymentProviderPort : PaymentProviderPort {

    override fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse {
        val isTwoStage = !request.capture
        return CreatePaymentResponse(
            externalId = "stub-${UUID.randomUUID()}",
            status = if (isTwoStage) ProviderPaymentStatus.WAITING_FOR_CAPTURE
            else ProviderPaymentStatus.SUCCEEDED,
            confirmationUrl = null,
            paymentMethodSaved = request.savePaymentMethod,
            paymentMethodId = if (request.paymentMethodId != null) request.paymentMethodId
            else if (request.savePaymentMethod) "stub-pm-${UUID.randomUUID()}"
            else null,
            expiresAt = if (isTwoStage) Instant.now().plus(7, ChronoUnit.DAYS) else null,
        )
    }

    override fun capturePayment(
        externalId: String,
        amountKopecks: Long?,
        idempotencyKey: String?,
        receipt: Receipt?,
    ): CaptureResult =
        CaptureResult(externalId = externalId, status = ProviderPaymentStatus.SUCCEEDED)

    override fun sendClosingReceipt(externalId: String, receipt: Receipt): Boolean = true

    override fun cancelPayment(externalId: String, idempotencyKey: String?): CancelResult =
        CancelResult(externalId = externalId, status = ProviderPaymentStatus.CANCELED)

    override fun refundPayment(request: RefundRequest): RefundResponse =
        RefundResponse(refundId = "stub-refund-${UUID.randomUUID()}", status = ProviderRefundStatus.SUCCEEDED)

    override fun getPaymentStatus(externalId: String): ProviderPaymentStatus =
        ProviderPaymentStatus.SUCCEEDED

    override fun getPaymentDetails(externalId: String): ProviderPaymentDetails =
        ProviderPaymentDetails(
            status = ProviderPaymentStatus.SUCCEEDED,
            amountKopecks = 0,      // STUB: amount verification skipped (amountKopecks=0 signals stub mode)
            currency = "RUB",
            metadata = emptyMap(),  // STUB: no metadata → booking_id verification skipped
            recipientAccountId = null, // STUB: recipient check skipped
        )

    override fun getRefundDetails(refundId: String): ProviderRefundDetails =
        ProviderRefundDetails(status = ProviderRefundStatus.SUCCEEDED, refundId = refundId)

    override fun bindCard(request: BindCardRequest): BindCardResponse =
        BindCardResponse(
            externalPaymentId = "stub-bind-${UUID.randomUUID()}",
            confirmationUrl = null,
        )

    override fun getPaymentMethodDetails(paymentMethodId: String): ProviderPaymentMethodDetails =
        ProviderPaymentMethodDetails(
            paymentMethodId = paymentMethodId,
            active = true,
            cardType = "Visa",
            cardLast4 = "4242",
            cardExpiryMonth = 12,
            cardExpiryYear = 2030,
        )
}
