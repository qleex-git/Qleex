package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.*
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PaymentFlowV2Batch2Test {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var refundRepository: RefundRepository

    @Mock lateinit var providerPort: PaymentProviderPort

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService

    @Mock lateinit var deviceTrustService: DeviceTrustService

    @Mock lateinit var reconfirmationIntentRepository: com.qleex.payments.repository.PaymentReconfirmationIntentRepository

    @Mock lateinit var auditService: AuditService

    private val meterRegistry = SimpleMeterRegistry()

    private val noOpTM = object : PlatformTransactionManager {
        override fun getTransaction(def: TransactionDefinition?) = SimpleTransactionStatus()
        override fun commit(status: TransactionStatus) {}
        override fun rollback(status: TransactionStatus) {}
    }

    private lateinit var paymentService: PaymentService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        profile.platformFeePercent = BigDecimal.ZERO
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 100000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(
        paymentMode: PaymentMode = PaymentMode.DEPOSIT_PLUS_CASH,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
            paymentMode = paymentMode,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    private fun testPayment(
        booking: Booking = testBooking(),
        status: PaymentStatus = PaymentStatus.AUTHORIZED,
        captureMode: CaptureMode? = CaptureMode.TWO_STAGE,
        depositAmountKopecks: Int? = 20000,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = 100000,
            status = status,
            externalId = "ext-123",
            platformFeePercentSnapshot = BigDecimal.ZERO,
            captureMode = captureMode,
            depositAmountKopecks = depositAmountKopecks,
        )
        setId(payment, paymentId)
        return payment
    }

    @BeforeEach
    fun setUp() {
        paymentService = PaymentService(
            paymentRepository = paymentRepository,
            refundRepository = refundRepository,
            providerPort = providerPort,
            appUrlProperties = AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            outboxService = outboxService,
            savedPaymentMethodService = savedPaymentMethodService,
            deviceTrustService = deviceTrustService,
            autopayProperties = AutopayProperties(),
            deviceTrustProperties = DeviceTrustProperties(),
            reconfirmationIntentRepository = reconfirmationIntentRepository,
            auditService = auditService,
            meterRegistry = meterRegistry,
            paymentFlowProperties = PaymentFlowProperties(depositPercent = 20, provider = "STUB"),
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            transactionManager = noOpTM,
        )
    }

    // --- PaymentAction sealed interface ---

    @Test
    fun `PaymentAction CaptureFull is singleton`() {
        assertSame(PaymentAction.CaptureFull, PaymentAction.CaptureFull)
    }

    @Test
    fun `PaymentAction CaptureDeposit carries amount`() {
        val action = PaymentAction.CaptureDeposit(20000)
        assertEquals(20000, action.amountKopecks)
    }

    @Test
    fun `PaymentAction VoidAuth is singleton`() {
        assertSame(PaymentAction.VoidAuth, PaymentAction.VoidAuth)
    }

    @Test
    fun `PaymentAction RefundFull carries amount`() {
        val action = PaymentAction.RefundFull(100000)
        assertEquals(100000, action.amountKopecks)
    }

    @Test
    fun `PaymentAction RefundPartial carries amount`() {
        val action = PaymentAction.RefundPartial(80000)
        assertEquals(80000, action.refundKopecks)
    }

    @Test
    fun `PaymentAction NoAction is singleton`() {
        assertSame(PaymentAction.NoAction, PaymentAction.NoAction)
    }

    // --- capturePayment ---

    @Test
    fun `capturePayment succeeds for AUTHORIZED payment`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), isNull(), any())).thenReturn(
            CaptureResult("ext-123", ProviderPaymentStatus.SUCCEEDED)
        )

        paymentService.capturePayment(bookingId)

        assertEquals(PaymentStatus.CAPTURED, payment.status)
        assertNull(payment.holdExpiresAt)
        verify(providerPort).capturePayment(eq("ext-123"), isNull(), any())
    }

    @Test
    fun `capturePayment is idempotent for already CAPTURED`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        paymentService.capturePayment(bookingId)

        verify(providerPort, never()).capturePayment(any(), any(), any())
    }

    @Test
    fun `capturePayment throws for wrong status`() {
        val payment = testPayment(status = PaymentStatus.PENDING)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            paymentService.capturePayment(bookingId)
        }
    }

    @Test
    fun `capturePayment with recovery on failure`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), isNull(), any())).thenThrow(RuntimeException("timeout"))
        whenever(providerPort.getPaymentStatus("ext-123")).thenReturn(ProviderPaymentStatus.SUCCEEDED)

        paymentService.capturePayment(bookingId)

        assertEquals(PaymentStatus.CAPTURED, payment.status)
    }

    @Test
    fun `capturePayment recovery - still authorized`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), isNull(), any())).thenThrow(RuntimeException("timeout"))
        whenever(providerPort.getPaymentStatus("ext-123")).thenReturn(ProviderPaymentStatus.WAITING_FOR_CAPTURE)

        paymentService.capturePayment(bookingId)

        assertEquals(PaymentStatus.AUTHORIZED, payment.status)  // unchanged
    }

    // --- voidPayment ---

    @Test
    fun `voidPayment succeeds for AUTHORIZED payment`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.cancelPayment(eq("ext-123"), any())).thenReturn(
            CancelResult("ext-123", ProviderPaymentStatus.CANCELED)
        )

        paymentService.voidPayment(bookingId)

        assertEquals(PaymentStatus.CANCELED, payment.status)
        verify(providerPort).cancelPayment(eq("ext-123"), any())
    }

    @Test
    fun `voidPayment is idempotent for already CANCELED`() {
        val payment = testPayment(status = PaymentStatus.CANCELED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        paymentService.voidPayment(bookingId)

        verify(providerPort, never()).cancelPayment(any(), any())
    }

    // --- partialCapture ---

    @Test
    fun `partialCapture captures specified amount`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), eq(20000), any())).thenReturn(
            CaptureResult("ext-123", ProviderPaymentStatus.SUCCEEDED)
        )

        paymentService.partialCapture(bookingId, 20000)

        assertEquals(PaymentStatus.CAPTURED, payment.status)
        verify(providerPort).capturePayment(eq("ext-123"), eq(20000), any())
    }

    // --- resolveArrivalAction ---

    @Test
    fun `resolveArrivalAction returns CaptureFull for AUTHORIZED payment`() {
        val booking = testBooking()
        val payment = testPayment(booking = booking, status = PaymentStatus.AUTHORIZED)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolveArrivalAction(booking)

        assertEquals(PaymentAction.CaptureFull, action)
    }

    @Test
    fun `resolveArrivalAction returns NoAction for CAPTURED payment`() {
        val booking = testBooking()
        val payment = testPayment(booking = booking, status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolveArrivalAction(booking)

        assertEquals(PaymentAction.NoAction, action)
    }

    @Test
    fun `resolveArrivalAction returns NoAction when no payment`() {
        val booking = testBooking()
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)

        val action = paymentService.resolveArrivalAction(booking)

        assertEquals(PaymentAction.NoAction, action)
    }

    // --- resolvePaymentAction (cancel) ---

    @Test
    fun `resolvePaymentAction - master cancel, TWO_STAGE AUTHORIZED = VoidAuth`() {
        val booking = testBooking()
        val payment = testPayment(booking = booking, status = PaymentStatus.AUTHORIZED, captureMode = CaptureMode.TWO_STAGE)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.MASTER, false)
        assertEquals(PaymentAction.VoidAuth, action)
    }

    @Test
    fun `resolvePaymentAction - master cancel, IMMEDIATE CAPTURED = RefundFull`() {
        val booking = testBooking()
        val payment = testPayment(booking = booking, status = PaymentStatus.CAPTURED, captureMode = CaptureMode.IMMEDIATE)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.MASTER, false)
        assertTrue(action is PaymentAction.RefundFull)
        assertEquals(100000, (action as PaymentAction.RefundFull).amountKopecks)
    }

    @Test
    fun `resolvePaymentAction - client non-late cancel, TWO_STAGE AUTHORIZED = VoidAuth`() {
        val booking = testBooking()
        val payment = testPayment(booking = booking, status = PaymentStatus.AUTHORIZED, captureMode = CaptureMode.TWO_STAGE)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.CLIENT, false)
        assertEquals(PaymentAction.VoidAuth, action)
    }

    @Test
    fun `resolvePaymentAction - client late cancel, FULL_CARD, TWO_STAGE = CaptureDeposit`() {
        val booking = testBooking(paymentMode = PaymentMode.FULL_CARD)
        val payment = testPayment(booking = booking, status = PaymentStatus.AUTHORIZED, captureMode = CaptureMode.TWO_STAGE, depositAmountKopecks = 20000)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.CLIENT, true)
        assertTrue(action is PaymentAction.CaptureDeposit)
        assertEquals(20000, (action as PaymentAction.CaptureDeposit).amountKopecks)
    }

    @Test
    fun `resolvePaymentAction - client late cancel, FULL_CARD, IMMEDIATE = RefundPartial`() {
        val booking = testBooking(paymentMode = PaymentMode.FULL_CARD)
        val payment = testPayment(booking = booking, status = PaymentStatus.CAPTURED, captureMode = CaptureMode.IMMEDIATE, depositAmountKopecks = 20000)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.CLIENT, true)
        assertTrue(action is PaymentAction.RefundPartial)
        assertEquals(80000, (action as PaymentAction.RefundPartial).refundKopecks)
    }

    @Test
    fun `resolvePaymentAction - client late cancel, DEPOSIT_PLUS_CASH = NoAction`() {
        val booking = testBooking(paymentMode = PaymentMode.DEPOSIT_PLUS_CASH)
        val payment = testPayment(booking = booking, status = PaymentStatus.CAPTURED, captureMode = CaptureMode.IMMEDIATE)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolvePaymentAction(booking, CancelledBy.CLIENT, true)
        assertEquals(PaymentAction.NoAction, action)
    }

    // --- resolveNoShowAction ---

    @Test
    fun `resolveNoShowAction - FULL_CARD, TWO_STAGE = CaptureDeposit`() {
        val booking = testBooking(paymentMode = PaymentMode.FULL_CARD)
        val payment = testPayment(booking = booking, status = PaymentStatus.AUTHORIZED, captureMode = CaptureMode.TWO_STAGE, depositAmountKopecks = 20000)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolveNoShowAction(booking)
        assertTrue(action is PaymentAction.CaptureDeposit)
        assertEquals(20000, (action as PaymentAction.CaptureDeposit).amountKopecks)
    }

    @Test
    fun `resolveNoShowAction - DEPOSIT_PLUS_CASH = NoAction`() {
        val booking = testBooking(paymentMode = PaymentMode.DEPOSIT_PLUS_CASH)
        val payment = testPayment(booking = booking, status = PaymentStatus.CAPTURED, captureMode = CaptureMode.IMMEDIATE)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        val action = paymentService.resolveNoShowAction(booking)
        assertEquals(PaymentAction.NoAction, action)
    }

    // --- executePaymentAction ---

    @Test
    fun `executePaymentAction dispatches CaptureFull`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), isNull(), any())).thenReturn(
            CaptureResult("ext-123", ProviderPaymentStatus.SUCCEEDED)
        )

        paymentService.executePaymentAction(bookingId, PaymentAction.CaptureFull)

        verify(providerPort).capturePayment(eq("ext-123"), isNull(), any())
    }

    @Test
    fun `executePaymentAction dispatches VoidAuth`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.cancelPayment(eq("ext-123"), any())).thenReturn(
            CancelResult("ext-123", ProviderPaymentStatus.CANCELED)
        )

        paymentService.executePaymentAction(bookingId, PaymentAction.VoidAuth)

        verify(providerPort).cancelPayment(eq("ext-123"), any())
    }

    @Test
    fun `executePaymentAction NoAction does nothing`() {
        paymentService.executePaymentAction(bookingId, PaymentAction.NoAction)

        verifyNoInteractions(providerPort)
    }

    // --- Observability ---

    @Test
    fun `capturePayment increments counter`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), isNull(), any())).thenReturn(
            CaptureResult("ext-123", ProviderPaymentStatus.SUCCEEDED)
        )

        paymentService.capturePayment(bookingId)

        assertEquals(1.0, meterRegistry.counter("payments.captured").count())
    }

    @Test
    fun `voidPayment increments counter`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.cancelPayment(eq("ext-123"), any())).thenReturn(
            CancelResult("ext-123", ProviderPaymentStatus.CANCELED)
        )

        paymentService.voidPayment(bookingId)

        assertEquals(1.0, meterRegistry.counter("payments.voided").count())
    }

    @Test
    fun `partialCapture increments counter`() {
        val payment = testPayment()
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(providerPort.capturePayment(eq("ext-123"), eq(20000), any())).thenReturn(
            CaptureResult("ext-123", ProviderPaymentStatus.SUCCEEDED)
        )

        paymentService.partialCapture(bookingId, 20000)

        assertEquals(1.0, meterRegistry.counter("payments.partial_captured").count())
    }
}
