package com.qleex.payments.provider

import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties("app.payments.tbank")
data class TBankProperties(
    val terminalKey: String = "",
    val password: String = "",
    val baseUrl: String = "https://securepay.tinkoff.ru",
    val returnUrl: String = "",
    val successUrl: String = "",
    val failUrl: String = "",
    val notificationUrl: String = "",
    val holdDurationDays: Int = 7,
    val webhookAllowedIps: List<String> = emptyList(),
    val allowedPaymentHosts: Set<String> = setOf("securepay.tinkoff.ru", "rest-api-test.tinkoff.ru"),
    /**
     * 54-ФЗ. Система налогообложения мерчанта (per-terminal). Передаётся в Receipt.Taxation.
     * Spring boot биндит YAML значение `usn_income` → `ReceiptTaxation.USN_INCOME` по имени enum;
     * опечатка в YAML → BindException на старте (вместо тихого fallback).
     * Default: USN_INCOME — наиболее частый кейс для бьюти-платформ на старте.
     */
    val taxation: ReceiptTaxation = ReceiptTaxation.USN_INCOME,
    /**
     * 54-ФЗ. Включает построение Receipt в Init/Confirm/Cancel/SendClosingReceipt.
     * **Default: false** — безопасный opt-in: в проде явно включаем после регистрации в ОФД
     * через T-Bank (иначе T-Bank вернёт ошибку на Init если ОФД ждёт receipt, но не наоборот).
     */
    val receiptEnabled: Boolean = false,
)
