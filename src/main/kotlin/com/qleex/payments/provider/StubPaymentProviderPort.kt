package com.qleex.payments.provider

import java.util.UUID

class StubPaymentProviderPort : PaymentProviderPort {

    override fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse =
        CreatePaymentResponse(
            externalId = "stub-${UUID.randomUUID()}",
            status = ProviderPaymentStatus.SUCCEEDED,
            confirmationUrl = null,
            paymentMethodSaved = request.savePaymentMethod,
            paymentMethodId = if (request.paymentMethodId != null) request.paymentMethodId
                else if (request.savePaymentMethod) "stub-pm-${UUID.randomUUID()}"
                else null,
        )

    override fun refundPayment(request: RefundRequest): RefundResponse =
        RefundResponse(refundId = "stub-refund-${UUID.randomUUID()}", status = "succeeded")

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
