package com.qleex.payments.fiscal

/**
 * Provider-agnostic 54-ФЗ fiscal model.
 *
 * Lives in `payments/fiscal/` (not `payments/provider/`) because
 * the fiscalisation contract is independent of the acquiring
 * provider — T-Bank today, YooKassa or another tomorrow. Each
 * provider's port translates these types into its own wire format
 * (T-Bank `Receipt` block, YooKassa `Receipt` object, ATOL OFD
 * direct API, etc.). The provider is the mapper; this package
 * owns the domain.
 *
 * Source for tax/payment-method/payment-object enums:
 *   https://developer.tbank.ru/eacq/api/init (2026-04 snapshot)
 *   ФЗ-54 tag references in inline KDoc.
 */

/**
 * 54-ФЗ Receipt. Translates to provider-specific Receipt blocks at
 * the port boundary (T-Bank/YooKassa Init/Confirm/Cancel calls).
 * Must contain at least one of email or phone — ОФД uses these to
 * deliver the digital receipt to the customer.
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

/**
 * F68: T-Bank's `Receipt.Items[].Amount` must equal `Price × Quantity`
 * exactly — a mismatch causes the fiscal step to reject the receipt
 * (and per 54-ФЗ that bricks the corresponding payment in the OFD
 * pipeline). [amountKopecks] is a computed getter, not a stored field,
 * so the invariant is enforced structurally — it cannot drift apart
 * from `priceKopecks * quantity` regardless of caller behaviour. The
 * `init` guards (positive price, positive quantity) keep the product
 * positive. No additional `require` on the relation is needed.
 */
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
 * Система налогообложения (per-terminal). Wire-format mapped via T-Bank's
 * Taxation field; YooKassa uses the same vocabulary under different keys.
 * Note: ЕНВД (envd) отсутствует — режим отменён в 2021.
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
 * Ставка НДС позиции чека.
 * Заметка: VAT20/VAT120 deprecated с 2026 (ставка изменилась на 22% в РФ);
 * если у мерчанта по-прежнему действует 20% — провайдер вернёт ошибку.
 * Используй VAT22/VAT122 в 2026+.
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
