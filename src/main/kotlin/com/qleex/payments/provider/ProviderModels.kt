package com.qleex.payments.provider

import java.time.Instant
import java.util.UUID

data class CreatePaymentRequest(
    val idempotencyKey: UUID,
    val amountKopecks: Long,
    val description: String,
    val returnUrl: String,
    val metadata: Map<String, String> = emptyMap(),
    val savePaymentMethod: Boolean = false,
    val paymentMethodId: String? = null,
    val merchantCustomerId: String? = null,
    val capture: Boolean = true,
    val operationContext: OperationContext? = null,
    /**
     * 54-ФЗ онлайн-чек: передаётся ОФД (через эквайринг) при init.
     * null → провайдер не пробивает чек (legacy режим, fallback).
     */
    val receipt: Receipt? = null,
)

/**
 * COF (Credential-on-File) operation context for T-Bank OperationInitiatorType.
 * Other providers may ignore this field.
 */
enum class OperationContext {
    /** Обычный платёж без сохранения карты → T-Bank "0" */
    STANDARD,

    /** Первый платёж + сохранение карты (CIT CC) → T-Bank "1" */
    FIRST_CARD_SAVE,

    /** Повторный платёж saved card, клиент инициировал (CIT COF) → T-Bank "2" */
    RETURNING_CUSTOMER,

    /** Автоплатёж подписки (MIT Recurring) → T-Bank "R" */
    RECURRING,

    /** Чаевые post-service (MIT Delayed) → T-Bank "D" */
    DELAYED_CHARGE,

    /** No-show штраф (MIT No-Show) → T-Bank "N" */
    NO_SHOW,
}

data class CreatePaymentResponse(
    val externalId: String,
    val status: ProviderPaymentStatus,
    val confirmationUrl: String?,
    val paymentMethodSaved: Boolean = false,
    val paymentMethodId: String? = null,
    val expiresAt: Instant? = null,
)

data class RefundRequest(
    val idempotencyKey: UUID,
    val externalId: String,
    val amountKopecks: Long,
    /**
     * Возвратный 54-ФЗ чек. Items должны соответствовать возвращаемой сумме.
     * null → провайдер не пробивает возвратный чек (legacy режим, fallback).
     */
    val receipt: Receipt? = null,
)

data class RefundResponse(
    val refundId: String,
    val status: ProviderRefundStatus,
)

enum class ProviderPaymentStatus {
    PENDING,
    SUCCEEDED,
    CANCELED,
    WAITING_FOR_CAPTURE,
}

data class ProviderPaymentDetails(
    val status: ProviderPaymentStatus,
    val amountKopecks: Long,
    val currency: String = "RUB",
    val metadata: Map<String, String> = emptyMap(),
    val recipientAccountId: String? = null, // null = skip check (STUB mode or field absent in response)
    val expiresAt: java.time.Instant? = null, // hold expiry for WAITING_FOR_CAPTURE (source of truth from provider)
)

enum class ProviderRefundStatus { PENDING, SUCCEEDED, FAILED }

data class ProviderRefundDetails(
    val status: ProviderRefundStatus,
    val refundId: String,
)

data class BindCardRequest(
    val idempotencyKey: UUID,
    val returnUrl: String,
    val merchantCustomerId: String,
)

data class BindCardResponse(
    val externalPaymentId: String,
    val confirmationUrl: String?,
)

data class CaptureResult(val externalId: String, val status: ProviderPaymentStatus)
data class CancelResult(val externalId: String, val status: ProviderPaymentStatus)

data class ProviderPaymentMethodDetails(
    val paymentMethodId: String,
    val active: Boolean,
    val cardType: String? = null,
    val cardLast4: String? = null,
    val cardExpiryMonth: Int? = null,
    val cardExpiryYear: Int? = null,
)

// ── 54-ФЗ онлайн-чек (FFD 1.05/1.2 совместимая модель) ──

/**
 * Provider-agnostic 54-ФЗ Receipt. Translates to T-Bank/YooKassa/etc Receipt блоки.
 * Должен содержать Email или Phone (минимум один) — ОФД отправляет чек клиенту.
 */
data class Receipt(
    val email: String? = null,
    val phone: String? = null,
    val taxation: ReceiptTaxation,
    val items: List<ReceiptItem>,
) {
    init {
        require(email != null || phone != null) {
            "Receipt: при формировании 54-ФЗ чека требуется email или phone клиента"
        }
        require(items.isNotEmpty()) { "Receipt.items не может быть пустым" }
        require(items.size <= 100) { "Receipt.items: максимум 100 позиций (ограничение ОФД)" }
    }
}

data class ReceiptItem(
    val name: String,
    val priceKopecks: Long,
    val quantity: Int = 1,
    val tax: ReceiptTaxRate = ReceiptTaxRate.NONE,
    val paymentMethod: ReceiptPaymentMethod = ReceiptPaymentMethod.FULL_PAYMENT,
    val paymentObject: ReceiptPaymentObject = ReceiptPaymentObject.SERVICE,
) {
    init {
        require(name.isNotBlank()) { "ReceiptItem.name не может быть пустым" }
        require(name.length <= 128) { "ReceiptItem.name: максимум 128 символов (54-ФЗ)" }
        require(priceKopecks > 0L) { "ReceiptItem.priceKopecks должен быть > 0" }
        require(quantity > 0) { "ReceiptItem.quantity должен быть > 0" }
    }
    val amountKopecks: Long get() = priceKopecks * quantity
}

/**
 * Система налогообложения (per-terminal). T-Bank Taxation поле.
 * Source: https://developer.tbank.ru/eacq/api/init (2026-04).
 * Note: ЕНВД (envd) отсутствует в API — режим отменён в 2021.
 */
enum class ReceiptTaxation(val wireValue: String) {
    /** Общая система налогообложения (ОСН). */
    OSN("osn"),
    /** УСН доходы. */
    USN_INCOME("usn_income"),
    /** УСН доходы минус расходы. */
    USN_INCOME_OUTCOME("usn_income_outcome"),
    /** Патентная система. */
    PATENT("patent"),
    /** Единый сельскохозяйственный налог. */
    ESN("esn"),
}

/**
 * Ставка НДС позиции чека. T-Bank Tax поле.
 * Source: https://developer.tbank.ru/eacq/api/init (2026-04).
 * Заметка: VAT20/VAT120 deprecated с 2026 (ставка изменилась на 22% в РФ); если у мерчанта
 * по-прежнему действует 20% — провайдер вернёт ошибку. Используй VAT22/VAT122 в 2026+.
 */
enum class ReceiptTaxRate(val wireValue: String) {
    /** Без НДС (самозанятые, УСН без НДС, физлица). */
    NONE("none"),
    VAT0("vat0"),
    VAT5("vat5"),
    VAT7("vat7"),
    VAT10("vat10"),
    VAT22("vat22"),
    /** Расчётная 5/105 (для предоплат). */
    VAT105("vat105"),
    /** Расчётная 7/107. */
    VAT107("vat107"),
    /** Расчётная 10/110. */
    VAT110("vat110"),
    /** Расчётная 22/122 (для предоплат на ОСН). */
    VAT122("vat122"),
}

/** Признак способа расчёта (54-ФЗ tag 1214). */
enum class ReceiptPaymentMethod(val wireValue: String) {
    /** Полная предоплата 100% до получения услуги. */
    FULL_PREPAYMENT("full_prepayment"),
    /** Частичная предоплата (часть стоимости). */
    PREPAYMENT("prepayment"),
    /** Аванс (без указания услуги). */
    ADVANCE("advance"),
    /** Полный расчёт в момент оказания услуги. */
    FULL_PAYMENT("full_payment"),
    /** Частичный расчёт + кредит. */
    PARTIAL_PAYMENT("partial_payment"),
    /** Передача в кредит. */
    CREDIT("credit"),
    /** Оплата кредита. */
    CREDIT_PAYMENT("credit_payment"),
}

/** Признак предмета расчёта (54-ФЗ tag 1212). */
enum class ReceiptPaymentObject(val wireValue: String) {
    /** Товар. */
    COMMODITY("commodity"),
    /** Подакцизный товар. */
    EXCISE("excise"),
    /** Работа. */
    JOB("job"),
    /** Услуга. */
    SERVICE("service"),
    /** Платёж (например, аванс/задаток без указания товара). */
    PAYMENT("payment"),
    /** Агентское вознаграждение. */
    AGENT_COMMISSION("agent_commission"),
    /** Составной предмет. */
    COMPOSITE("composite"),
    /** Иной. */
    ANOTHER("another"),
}
