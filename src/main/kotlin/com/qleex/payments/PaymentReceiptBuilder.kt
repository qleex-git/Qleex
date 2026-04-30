package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.fiscal.Receipt
import com.qleex.payments.fiscal.ReceiptItem
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.provider.TBankProperties
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * 54-ФЗ Receipt builder.
 *
 * Используется PaymentCreationService и PaymentRefundService для построения единого
 * provider-agnostic Receipt объекта. T-Bank/YooKassa порты переводят его в свой wire format.
 *
 * **Контракт**:
 * - Email/Phone: первый EMAIL/PHONE identity клиента (один из двух обязателен по 54-ФЗ).
 *   Если ни одного нет → null (Receipt не пробивается, провайдер пропускает чек, метрика растёт).
 * - DEPOSIT: paymentMethod=PREPAYMENT, paymentObject=PAYMENT (частичный аванс).
 * - REMAINING/TIP: paymentMethod=FULL_PAYMENT, paymentObject=SERVICE.
 * - GIFT_CARD/PACKAGE: paymentMethod=FULL_PREPAYMENT, paymentObject=PAYMENT
 *   (100% оплата сейчас за будущие сессии — fixed 2026-04-30 W3.9).
 * - Refund: см. [buildForRefund] — те же items, но как «возврат прихода».
 * - Tax: NONE (Qleex/самозанятые на УСН без НДС). Поднимем когда платформа перейдёт на ОСН.
 * - Taxation: per-terminal из [TBankProperties.taxation] (enum, валидируется на старте).
 *
 * Класс открыт автоматически через kotlin-spring plugin (allopen для @Component).
 */
@Component
class PaymentReceiptBuilder(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val tBankProperties: TBankProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun buildForCreate(booking: Booking, amountKopecks: Long, role: PaymentRole): Receipt? =
        buildInternal(booking, amountKopecks, role, refund = false)

    /**
     * Возвратный чек: одна позиция с изначальным item, но в provider-API передаётся как «возврат прихода».
     * Признак возврата делает T-Bank автоматически (передача Receipt в Cancel-запросе).
     */
    fun buildForRefund(booking: Booking, amountKopecks: Long, role: PaymentRole): Receipt? =
        buildInternal(booking, amountKopecks, role, refund = true)

    private fun buildInternal(
        booking: Booking,
        amountKopecks: Long,
        role: PaymentRole,
        refund: Boolean,
    ): Receipt? {
        val (email, phone) = resolveCustomerContacts(booking.client.id!!)
        if (email == null && phone == null) {
            log.warn(
                "PaymentReceiptBuilder: no email/phone for client {} — Receipt skipped (54-ФЗ chek will be missed)",
                booking.client.id,
            )
            return null
        }
        val prefix = if (refund) "Возврат: " else ""
        val itemName = (prefix + when (role) {
            PaymentRole.DEPOSIT -> "Депозит — ${booking.service.name}"
            PaymentRole.REMAINING -> "Доплата — ${booking.service.name}"
            PaymentRole.TIP -> "Чаевые мастеру — ${booking.service.name}"
            PaymentRole.GIFT_CARD_PURCHASE -> "Покупка подарочного сертификата"
            PaymentRole.PACKAGE_PURCHASE -> "Покупка пакета услуг"
        }).take(128)
        // 54-ФЗ tag 1214 PaymentMethod semantics:
        //   PREPAYMENT       = partial prepay for unrendered service
        //   FULL_PREPAYMENT  = 100% prepay for unrendered service
        //   FULL_PAYMENT     = paid at-or-after service delivery
        // GIFT_CARD/PACKAGE buyers pay NOW for sessions redeemed
        // LATER → FULL_PREPAYMENT, not FULL_PAYMENT (which would imply
        // service was rendered at checkout). REMAINING/TIP stay
        // FULL_PAYMENT — they're paid online but at-or-near the
        // appointment, treated as point-of-service settlement.
        val paymentMethod = when (role) {
            PaymentRole.DEPOSIT -> ReceiptPaymentMethod.PREPAYMENT
            PaymentRole.GIFT_CARD_PURCHASE,
            PaymentRole.PACKAGE_PURCHASE -> ReceiptPaymentMethod.FULL_PREPAYMENT
            PaymentRole.REMAINING,
            PaymentRole.TIP -> ReceiptPaymentMethod.FULL_PAYMENT
        }
        val paymentObject = when (role) {
            // Авансы (депозит, подарочные карты, пакеты) = "payment" (54-ФЗ tag 1212).
            PaymentRole.DEPOSIT,
            PaymentRole.GIFT_CARD_PURCHASE,
            PaymentRole.PACKAGE_PURCHASE -> ReceiptPaymentObject.PAYMENT
            // Доплата и чаевые — это уже оплата конкретной услуги.
            PaymentRole.REMAINING, PaymentRole.TIP -> ReceiptPaymentObject.SERVICE
        }
        return Receipt(
            email = email,
            phone = phone,
            taxation = tBankProperties.taxation,
            items = listOf(
                ReceiptItem(
                    name = itemName,
                    priceKopecks = amountKopecks,
                    quantity = 1,
                    tax = ReceiptTaxRate.NONE,
                    paymentMethod = paymentMethod,
                    paymentObject = paymentObject,
                ),
            ),
        )
    }

    private fun resolveCustomerContacts(userId: UUID): Pair<String?, String?> {
        val identities = userAuthIdentityRepository.findAllByUserId(userId)
        val email = identities.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId
        val phone = identities.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId
        return email to phone
    }
}
