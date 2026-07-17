package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.giftcards.GiftCardService
import com.qleex.giftcards.entity.GiftCard
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.packages.PackageService
import com.qleex.packages.entity.ClientPackage
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import com.qleex.promo.entity.PromoCode
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Money-critical unit tests for [BookingFundingReversalService].
 *
 * Verifies the action-independent restore fan-out (gift card / package) and the
 * promo lifecycle routing (RETURNED on full-refund actions, CONSUMED on penalty
 * actions). All collaborators are mocked; the Booking is a real entity with its
 * funding-source associations stubbed.
 */
@ExtendWith(MockitoExtension::class)
class BookingFundingReversalServiceTest {

    @Mock lateinit var giftCardService: GiftCardService
    @Mock lateinit var packageService: PackageService
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var promoCodeService: PromoCodeService

    private lateinit var service: BookingFundingReversalService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val giftCardId = UUID.fromString("00000000-0000-0000-0000-000000000080")
    private val packageId = UUID.fromString("00000000-0000-0000-0000-000000000090")

    private val clientUser = testUser(role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun masterProfile(): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)

    private fun masterService(master: MasterProfile): MasterService =
        MasterTestFixtures.masterService(master = master, priceKopecks = 100000L, id = serviceId)

    private fun newBooking(depositPercent: Int = 20): Booking {
        val master = masterProfile()
        val service = masterService(master)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = depositPercent,
        )
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        service = BookingFundingReversalService(
            giftCardService = giftCardService,
            packageService = packageService,
            paymentService = paymentService,
            promoCodeService = promoCodeService,
        )
    }

    // --- Action routing: refund vs capture is delegated to PaymentService ---

    @Test
    fun `reverse delegates resolved action to executePaymentAction`() {
        val booking = newBooking()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundFull(20000))

        service.reverse(booking, CancelledBy.CLIENT, isLate = false)

        verify(paymentService).resolvePaymentAction(eq(booking), eq(CancelledBy.CLIENT), eq(false))
        verify(paymentService).executePaymentAction(eq(bookingId), eq(PaymentAction.RefundFull(20000)))
    }

    @Test
    fun `reverseAll executes the capture action resolved for a late penalty`() {
        val booking = newBooking()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureDeposit(20000))

        service.reverseAll(booking, CancelledBy.MASTER, isLate = true)

        verify(paymentService).resolvePaymentAction(eq(booking), eq(CancelledBy.MASTER), eq(true))
        verify(paymentService).executePaymentAction(eq(bookingId), eq(PaymentAction.CaptureDeposit(20000)))
    }

    // --- Gift card restore (always on cancellation when amount > 0 and gift card present) ---

    @Test
    fun `reverse restores gift card balance when gift card was applied`() {
        val booking = newBooking()
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverse(booking, CancelledBy.CLIENT, isLate = false)

        verify(giftCardService).restoreBalance(giftCardId, 15000L)
    }

    @Test
    fun `reverse does not restore gift card when no gift card amount applied`() {
        val booking = newBooking()
        // giftCardAmountKopecks defaults to 0 → no restore even if a card were linked
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverse(booking, CancelledBy.CLIENT, isLate = false)

        verify(giftCardService, never()).restoreBalance(any(), any())
    }

    // --- Package session restore (always on cancellation when package present) ---

    @Test
    fun `reverse restores package session when booking used a package`() {
        val booking = newBooking()
        val clientPackage = mock<ClientPackage>()
        whenever(clientPackage.id).thenReturn(packageId)
        booking.clientPackage = clientPackage
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverse(booking, CancelledBy.CLIENT, isLate = false)

        verify(packageService).restoreSession(packageId)
    }

    @Test
    fun `reverse does not restore package session when booking had no package`() {
        val booking = newBooking()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverse(booking, CancelledBy.CLIENT, isLate = false)

        verify(packageService, never()).restoreSession(any())
    }

    // --- Late client cancel forfeits gift-card / package funding (penalty parity) ---

    @Test
    fun `reverseAll forfeits the deposit fraction of a gift card on a gift-card-only client late cancel`() {
        val booking = newBooking() // depositPercentSnapshot = 20
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        // GiftCardOnly → no card DEPOSIT Payment row → NoAction. The gift card bears the master's fee.
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        // Forfeit 20% (3000), restore the remaining 12000 — same fraction a card client loses.
        verify(giftCardService).restoreBalance(giftCardId, 12000L)
    }

    @Test
    fun `reverseAll restores the gift card in full when a card deposit already penalised (no double-penalty)`() {
        val booking = newBooking()
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        // Mixed gift-card + card: the card DEPOSIT penalty already levied the cancellation fee.
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureDeposit(20000))

        service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        // Full restore — the booking must not be penalised twice.
        verify(giftCardService).restoreBalance(giftCardId, 15000L)
    }

    @Test
    fun `reverseAll restores the gift card in full on a client late cancel when the master policy is 0 percent`() {
        val booking = newBooking(depositPercent = 0)
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        // 0% cancellation policy ⇒ no forfeit ⇒ full restore, and (no penalty) the promo is RETURNED.
        verify(giftCardService).restoreBalance(giftCardId, 15000L)
        verify(promoCodeService).returnOnCancel(eq(bookingId), any())
        verify(promoCodeService, never()).markConsumed(any())
        assertEquals("RETURNED", result.promoOutcome)
    }

    @Test
    fun `reverseAll forfeits package session on a client late cancel`() {
        val booking = newBooking()
        val clientPackage = mock<ClientPackage>()
        booking.clientPackage = clientPackage
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureDeposit(20000))

        service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        verify(packageService, never()).restoreSession(any())
    }

    @Test
    fun `reverseAll restores gift card on a MASTER cancel even when late`() {
        val booking = newBooking()
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.VoidAuth)

        // A master-initiated cancellation must never penalise the client, regardless of timing.
        service.reverseAll(booking, CancelledBy.MASTER, isLate = true)

        verify(giftCardService).restoreBalance(giftCardId, 15000L)
    }

    @Test
    fun `reverseAll restores gift card on a NON-late client cancel`() {
        val booking = newBooking()
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundFull(20000))

        service.reverseAll(booking, CancelledBy.CLIENT, isLate = false)

        verify(giftCardService).restoreBalance(giftCardId, 15000L)
    }

    @Test
    fun `reverseAll consumes promo when a gift card is forfeited on a client late cancel`() {
        val booking = newBooking()
        val giftCard = mock<GiftCard>()
        whenever(giftCard.id).thenReturn(giftCardId)
        booking.giftCard = giftCard
        booking.giftCardAmountKopecks = 15000L
        booking.promoCode = mock<PromoCode>()
        // GiftCardOnly funding → no DEPOSIT Payment row → NoAction, yet a real penalty
        // (the deposit fraction of the gift card is forfeited) occurs. Promo must be CONSUMED.
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        // 20% forfeited (a real penalty) ⇒ promo CONSUMED; the 80% remainder is restored.
        verify(giftCardService).restoreBalance(giftCardId, 12000L)
        verify(promoCodeService).markConsumed(eq(bookingId))
        verify(promoCodeService, never()).returnOnCancel(any(), any())
        assertEquals("CONSUMED", result.promoOutcome)
    }

    @Test
    fun `reverse (system path) restores package session — system cancels never penalise`() {
        val booking = newBooking()
        val clientPackage = mock<ClientPackage>()
        whenever(clientPackage.id).thenReturn(packageId)
        booking.clientPackage = clientPackage
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        service.reverse(booking, CancelledBy.SYSTEM, isLate = false)

        verify(packageService).restoreSession(packageId)
    }

    // --- Promo lifecycle: RETURNED on full-refund actions ---

    @Test
    fun `reverseAll returns promo usage on RefundFull and reports RETURNED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundFull(20000))

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = false)

        verify(promoCodeService).returnOnCancel(eq(bookingId), any())
        verify(promoCodeService, never()).markConsumed(any())
        assertEquals("RETURNED", result.promoOutcome)
        assertEquals(PaymentAction.RefundFull(20000), result.paymentAction)
    }

    @Test
    fun `reverseAll returns promo usage on VoidAuth and reports RETURNED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.VoidAuth)

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = false)

        verify(promoCodeService).returnOnCancel(eq(bookingId), any())
        assertEquals("RETURNED", result.promoOutcome)
    }

    @Test
    fun `reverseAll returns promo usage on NoAction and reports RETURNED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.NoAction)

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = false)

        verify(promoCodeService).returnOnCancel(eq(bookingId), any())
        assertEquals("RETURNED", result.promoOutcome)
    }

    // --- Promo lifecycle: CONSUMED on penalty actions ---

    @Test
    fun `reverseAll consumes promo usage on CaptureDeposit and reports CONSUMED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureDeposit(20000))

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        verify(promoCodeService).markConsumed(eq(bookingId))
        verify(promoCodeService, never()).returnOnCancel(any(), any())
        assertEquals("CONSUMED", result.promoOutcome)
    }

    @Test
    fun `reverseAll consumes promo usage on RefundPartial and reports CONSUMED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundPartial(5000))

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = true)

        verify(promoCodeService).markConsumed(eq(bookingId))
        assertEquals("CONSUMED", result.promoOutcome)
    }

    @Test
    fun `reverseAll consumes promo usage on CaptureFull and reports CONSUMED`() {
        val booking = newBooking()
        booking.promoCode = mock<PromoCode>()
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureFull)

        val result = service.reverseAll(booking, CancelledBy.MASTER, isLate = true)

        verify(promoCodeService).markConsumed(eq(bookingId))
        assertEquals("CONSUMED", result.promoOutcome)
    }

    // --- Promo absent: no promo call, null outcome ---

    @Test
    fun `reverseAll returns null promo outcome and touches no promo service when no promo code`() {
        val booking = newBooking()
        // promoCode stays null
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundFull(20000))

        val result = service.reverseAll(booking, CancelledBy.CLIENT, isLate = false)

        verify(promoCodeService, never()).returnOnCancel(any(), any())
        verify(promoCodeService, never()).markConsumed(any())
        assertEquals(null, result.promoOutcome)
    }
}
