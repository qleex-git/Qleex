package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.fiscal.ReceiptPaymentMethod
import com.qleex.payments.fiscal.ReceiptPaymentObject
import com.qleex.payments.fiscal.ReceiptTaxRate
import com.qleex.payments.fiscal.ReceiptTaxation
import com.qleex.payments.provider.TBankProperties
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

class PaymentReceiptBuilderTest {

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private val identityRepo: UserAuthIdentityRepository = mock()

    private fun authIdentity(provider: AuthProvider, value: String) =
        UserAuthIdentity(
            user = clientUser,
            provider = provider,
            providerUserId = value,
            verified = true,
        )

    private fun newBooking(serviceName: String = "Маникюр гель-лак", priceKopecks: Long = 250_000L): Booking {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow")
        val service = MasterTestFixtures.masterService(master = master, name = serviceName, priceKopecks = priceKopecks)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2026-05-01T10:00:00Z"),
            endsAt = Instant.parse("2026-05-01T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = priceKopecks,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    private fun builderWith(taxation: ReceiptTaxation = ReceiptTaxation.USN_INCOME): PaymentReceiptBuilder =
        PaymentReceiptBuilder(identityRepo, TBankProperties(taxation = taxation))

    // ── Email/Phone resolution ──

    @Test
    fun `buildForCreate returns null when client has no email and no phone`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(emptyList())
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)
        assertNull(receipt, "Receipt skipped when no contacts")
    }

    @Test
    fun `buildForCreate uses EMAIL identity when present`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.EMAIL, "alice@example.com"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals("alice@example.com", receipt.email)
        assertNull(receipt.phone)
    }

    @Test
    fun `buildForCreate uses PHONE identity when present`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals("+79991234567", receipt.phone)
        assertNull(receipt.email)
    }

    @Test
    fun `buildForCreate includes both email and phone when both present`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(
                authIdentity(AuthProvider.EMAIL, "bob@example.com"),
                authIdentity(AuthProvider.PHONE, "+79991234567"),
            )
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals("bob@example.com", receipt.email)
        assertEquals("+79991234567", receipt.phone)
    }

    // ── PaymentRole → PaymentMethod / PaymentObject mapping ──

    @Test
    fun `DEPOSIT maps to PREPAYMENT method and PAYMENT object`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals(1, receipt.items.size)
        with(receipt.items[0]) {
            assertEquals(ReceiptPaymentMethod.PREPAYMENT, paymentMethod)
            assertEquals(ReceiptPaymentObject.PAYMENT, paymentObject)
            assertTrue(name.startsWith("Депозит"), "name=$name")
        }
    }

    @Test
    fun `TIP maps to FULL_PAYMENT method and SERVICE object`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 10_000L, PaymentRole.TIP)!!
        with(receipt.items[0]) {
            assertEquals(ReceiptPaymentMethod.FULL_PAYMENT, paymentMethod)
            assertEquals(ReceiptPaymentObject.SERVICE, paymentObject)
            assertTrue(name.contains("Чаевые"), "name=$name")
        }
    }

    @Test
    fun `REMAINING maps to FULL_PAYMENT and SERVICE`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 200_000L, PaymentRole.REMAINING)!!
        with(receipt.items[0]) {
            assertEquals(ReceiptPaymentMethod.FULL_PAYMENT, paymentMethod)
            assertEquals(ReceiptPaymentObject.SERVICE, paymentObject)
        }
    }

    @Test
    fun `GIFT_CARD_PURCHASE maps to FULL_PREPAYMENT and PAYMENT (advance)`() {
        // Buying a gift card is 100% prepay for sessions redeemed
        // later — that's FULL_PREPAYMENT per 54-ФЗ tag 1214, not
        // FULL_PAYMENT (which would imply service was rendered at
        // the moment of payment). Fixed in W3.9 part 2 follow-up.
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 500_000L, PaymentRole.GIFT_CARD_PURCHASE)!!
        with(receipt.items[0]) {
            assertEquals(ReceiptPaymentMethod.FULL_PREPAYMENT, paymentMethod)
            assertEquals(ReceiptPaymentObject.PAYMENT, paymentObject)
            assertEquals("Покупка подарочного сертификата", name)
        }
    }

    @Test
    fun `PACKAGE_PURCHASE maps to FULL_PREPAYMENT and PAYMENT (advance)`() {
        // Same logic as GIFT_CARD_PURCHASE — buying a package now
        // for sessions used later = FULL_PREPAYMENT.
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 1_000_000L, PaymentRole.PACKAGE_PURCHASE)!!
        with(receipt.items[0]) {
            assertEquals(ReceiptPaymentMethod.FULL_PREPAYMENT, paymentMethod)
            assertEquals(ReceiptPaymentObject.PAYMENT, paymentObject)
            assertEquals("Покупка пакета услуг", name)
        }
    }

    // ── Refund receipt ──

    @Test
    fun `buildForRefund prefixes name with «Возврат» but keeps method-object mapping`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForRefund(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        with(receipt.items[0]) {
            assertTrue(name.startsWith("Возврат:"), "name=$name")
            assertEquals(ReceiptPaymentMethod.PREPAYMENT, paymentMethod)
            assertEquals(50_000L, priceKopecks)
            assertEquals(50_000L, amountKopecks)
        }
    }

    // ── Tax + Taxation ──

    @Test
    fun `tax is NONE for items (USN, no VAT)`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals(ReceiptTaxRate.NONE, receipt.items[0].tax)
    }

    @Test
    fun `taxation defaults to USN_INCOME from default props`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals(ReceiptTaxation.USN_INCOME, receipt.taxation)
    }

    @Test
    fun `taxation respects TBankProperties value (osn)`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith(taxation = ReceiptTaxation.OSN).buildForCreate(newBooking(), 50_000L, PaymentRole.DEPOSIT)!!
        assertEquals(ReceiptTaxation.OSN, receipt.taxation)
    }

    // Note: invalid taxation wire-value not testable here — Spring binding fails at boot
    // (TBankProperties.taxation is enum, опечатка → BindException).

    // ── Item invariants ──

    @Test
    fun `item amount equals price for quantity 1`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val receipt = builderWith().buildForCreate(newBooking(), 123_456L, PaymentRole.DEPOSIT)!!
        assertEquals(123_456L, receipt.items[0].priceKopecks)
        assertEquals(1, receipt.items[0].quantity)
        assertEquals(123_456L, receipt.items[0].amountKopecks)
    }

    @Test
    fun `name is truncated to 128 chars (54-FZ limit)`() {
        whenever(identityRepo.findAllByUserId(clientId)).thenReturn(
            listOf(authIdentity(AuthProvider.PHONE, "+79991234567"))
        )
        val longName = "Очень длинное название услуги ".repeat(20) // ~600 chars
        val receipt = builderWith().buildForCreate(newBooking(serviceName = longName), 50_000L, PaymentRole.DEPOSIT)!!
        assertTrue(receipt.items[0].name.length <= 128, "name.length=${receipt.items[0].name.length}")
    }
}
