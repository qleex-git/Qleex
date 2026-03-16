package com.qleex.payments.provider

interface PaymentProviderPort {
    fun createPayment(request: CreatePaymentRequest): CreatePaymentResponse
    fun capturePayment(externalId: String, amountKopecks: Int? = null): CaptureResult
    fun cancelPayment(externalId: String): CancelResult
    fun refundPayment(request: RefundRequest): RefundResponse
    fun getPaymentStatus(externalId: String): ProviderPaymentStatus
    fun getPaymentDetails(externalId: String): ProviderPaymentDetails
    fun getRefundDetails(refundId: String): ProviderRefundDetails
    fun bindCard(request: BindCardRequest): BindCardResponse
    fun getPaymentMethodDetails(paymentMethodId: String): ProviderPaymentMethodDetails
}
