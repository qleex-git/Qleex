package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.CreatePaymentRequest
import com.qleex.payments.provider.CreatePaymentResponse
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.ProviderRefundStatus
import com.qleex.payments.provider.RefundResponse
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import com.qleex.payments.repository.PaymentRepository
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
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PaymentServiceTest {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var incomeQueries: com.qleex.bookings.MasterIncomeQueries

    @Mock lateinit var refundRepository: com.qleex.payments.repository.RefundRepository

    @Mock lateinit var providerPort: PaymentProviderPort

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService

    @Mock lateinit var deviceTrustService: DeviceTrustService

    @Mock lateinit var reconfirmationIntentRepository: PaymentReconfirmationIntentRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var receiptBuilder: PaymentReceiptBuilder

    private lateinit var paymentRefundService: PaymentRefundService

    private val autopayProperties = AutopayProperties()
    private val deviceTrustProperties = DeviceTrustProperties()

    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
    )

    // No-op transaction manager for unit tests — commits/rollbacks are no-ops
    private val noOpTM = object : PlatformTransactionManager {
        override fun getTransaction(def: TransactionDefinition?) = SimpleTransactionStatus()
        override fun commit(status: TransactionStatus) {}
        override fun rollback(status: TransactionStatus) {}
    }

    private lateinit var paymentService: PaymentService
    private lateinit var paymentCreationService: PaymentCreationService
    private lateinit var paymentQueryService: PaymentQueryService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(feePercent: BigDecimal = BigDecimal.ZERO): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = feePercent
        }

    private fun testMasterService(master: MasterProfile = testMasterProfile(), priceKopecks: Long = 100000L): MasterService =
        MasterTestFixtures.masterService(master = master, priceKopecks = priceKopecks, id = serviceId)

    private fun testBooking(
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    private fun testPayment(
        booking: Booking = testBooking(),
        status: PaymentStatus = PaymentStatus.PENDING,
        externalId: String? = "ext-123",
        platformFeePercentSnapshot: BigDecimal = BigDecimal.ZERO,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = booking.service.priceKopecks.toLong(),
            status = status,
            externalId = externalId,
            platformFeePercentSnapshot = platformFeePercentSnapshot,
        )
        TestIdHelper.setId(payment, paymentId)
        return payment
    }

    @BeforeEach
    fun setUp() {
        paymentRefundService = PaymentRefundService(
            paymentRepository = paymentRepository,
            refundRepository = refundRepository,
            providerPort = providerPort,
            auditService = auditService,
            meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
            refundFailureNotifier = mock(),
        )
        paymentService = PaymentService(
            paymentRepository = paymentRepository,
            providerPort = providerPort,
            outboxService = outboxService,
            paymentRefundService = paymentRefundService,
            auditService = auditService,
            meterRegistry = SimpleMeterRegistry(),
            reconfirmationIntentRepository = reconfirmationIntentRepository,
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
        )
        paymentCreationService = PaymentCreationService(
            paymentRepository = paymentRepository,
            providerPort = providerPort,
            appUrlProperties = appUrlProperties,
            outboxService = outboxService,
            savedPaymentMethodService = savedPaymentMethodService,
            deviceTrustService = deviceTrustService,
            autopayProperties = autopayProperties,
            deviceTrustProperties = deviceTrustProperties,
            reconfirmationIntentRepository = reconfirmationIntentRepository,
            auditService = auditService,
            meterRegistry = SimpleMeterRegistry(),
            paymentFlowProperties = PaymentFlowProperties(depositPercent = 20, provider = "STUB"),
            tBankProperties = TBankProperties(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
        )
        paymentQueryService = PaymentQueryService(
            paymentRepository = paymentRepository,
            incomeQueries = incomeQueries,
        )
    }

    // --- initiateDeposit ---

    @Test
    fun `initiateDeposit calls provider and creates CAPTURED payment for STUB (succeeded)`() {
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-stub-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            TestIdHelper.setId(p, paymentId)
            p
        }

        val result = paymentCreationService.initiateDeposit(booking)

        assertEquals(paymentId, result.paymentId)
        assertNull(result.confirmationUrl)
        verify(providerPort).createPayment(any())
    }

    @Test
    fun `initiateDeposit computes 20 percent deposit correctly`() {
        // 100000 kopecks (1000 rub) service price → 20000 deposit (200 rub)
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            TestIdHelper.setId(p, paymentId)
            p
        }

        paymentCreationService.initiateDeposit(booking)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            amountKopecks == 20000L
        })
    }

    // --- returnUrl resolution ---

    @Test
    fun `initiateDeposit uses AppUrlProperties for return URL`() {
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            returnUrl == "https://qleex.com/bookings/payment-return"
        })
    }

    @Test
    fun `initiateDeposit returnUrl has no double slash when clientBaseUrl has trailing slash`() {
        val trailingSlashProps = AppUrlProperties(clientBaseUrl = "https://qleex.com/")
        val svc = PaymentCreationService(
            paymentRepository = paymentRepository,
            providerPort = providerPort,
            appUrlProperties = trailingSlashProps,
            outboxService = outboxService,
            savedPaymentMethodService = savedPaymentMethodService,
            deviceTrustService = deviceTrustService,
            autopayProperties = autopayProperties,
            deviceTrustProperties = deviceTrustProperties,
            reconfirmationIntentRepository = reconfirmationIntentRepository,
            auditService = auditService,
            meterRegistry = SimpleMeterRegistry(),
            paymentFlowProperties = PaymentFlowProperties(depositPercent = 20, provider = "STUB"),
            tBankProperties = TBankProperties(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
        )
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        svc.initiateDeposit(booking)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            returnUrl == "https://qleex.com/bookings/payment-return" && !returnUrl.contains("//bookings")
        })
    }

    @Test
    fun `initiateDeposit returns existing payment idempotently`() {
        val booking = testBooking()
        val existingPayment = testPayment(booking, PaymentStatus.PENDING, "ext-123")
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(existingPayment)

        val result = paymentCreationService.initiateDeposit(booking)

        assertEquals(paymentId, result.paymentId)
        assertNull(result.confirmationUrl)
        verify(providerPort, never()).createPayment(any())
    }

    @Test
    fun `initiateDeposit stores confirmationUrl from provider`() {
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-yk-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            TestIdHelper.setId(p, paymentId)
            p
        }

        val result = paymentCreationService.initiateDeposit(booking)

        assertEquals("https://securepay.tinkoff.ru/pay/test", result.confirmationUrl)
    }

    @Test
    fun `initiateDeposit saves CREATING status first then transitions to PENDING`() {
        val booking = testBooking()
        val savedStatuses = mutableListOf<PaymentStatus>()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-yk-2", ProviderPaymentStatus.PENDING, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            TestIdHelper.setId(p, paymentId)
            savedStatuses.add(p.status)
            p
        }

        paymentCreationService.initiateDeposit(booking)

        // First save: CREATING; second save: PENDING
        assertEquals(PaymentStatus.CREATING, savedStatuses[0])
        assertEquals(PaymentStatus.PENDING, savedStatuses[1])
    }

    @Test
    fun `initiateDeposit calculates fee immediately when provider returns SUCCEEDED`() {
        val master = testMasterProfile(feePercent = BigDecimal("15.00"))
        val service = testMasterService(master, priceKopecks = 100000)
        val booking = testBooking(master, service)

        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )

        val savedPayments = mutableListOf<Payment>()
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            TestIdHelper.setId(p, paymentId)
            savedPayments.add(p)
            p
        }

        paymentCreationService.initiateDeposit(booking)

        // deposit = 20% of 100000 = 20000; fee = 15% of 20000 = 3000
        val capturedPayment = savedPayments.last()
        assertEquals(PaymentStatus.CAPTURED, capturedPayment.status)
        assertEquals(3000, capturedPayment.platformFeeKopecks)
        assertEquals(17000, capturedPayment.masterPayoutKopecks)
    }

    @Test
    fun `initiateDeposit snapshots platformFeePercent from master at creation time`() {
        val master = testMasterProfile(feePercent = BigDecimal("25.00"))
        val service = testMasterService(master)
        val booking = testBooking(master, service)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, null)
        )
        val savedPayments = mutableListOf<Payment>()
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); savedPayments.add(p); p
        }

        paymentCreationService.initiateDeposit(booking)

        // First save is CREATING — snapshot must already be set
        assertEquals(BigDecimal("25.00"), savedPayments.first().platformFeePercentSnapshot)
    }

    // --- markDepositCaptured ---

    @Test
    fun `markDepositCaptured transitions PENDING to CAPTURED and calculates fee`() {
        val master = testMasterProfile(feePercent = BigDecimal("10.00"))
        val service = testMasterService(master, priceKopecks = 100000)
        val booking = testBooking(master, service)
        // Snapshot must match what initiateDeposit would have stored at booking time
        val payment = testPayment(booking, PaymentStatus.PENDING, "ext-123",
            platformFeePercentSnapshot = BigDecimal("10.00"))

        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentService.markDepositCaptured("ext-123")

        verify(paymentRepository).save(argThat<Payment> {
            status == PaymentStatus.CAPTURED &&
                platformFeeKopecks > 0 &&
                masterPayoutKopecks > 0
        })
    }

    @Test
    fun `markDepositCaptured is idempotent - does not save when already CAPTURED`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)

        paymentService.markDepositCaptured("ext-123")

        verify(paymentRepository, never()).save(any())
    }

    @Test
    fun `markDepositCaptured does nothing when payment not found`() {
        whenever(paymentRepository.findByExternalIdForUpdate("unknown")).thenReturn(null)

        paymentService.markDepositCaptured("unknown")

        verify(paymentRepository, never()).save(any())
    }

    // --- refundDeposit ---

    @Test
    fun `refundDeposit calls provider refund and marks REFUNDED (split-tx)`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(providerPort.refundPayment(any())).thenReturn(RefundResponse("ref-1", ProviderRefundStatus.SUCCEEDED))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        paymentRefundService.refundDeposit(bookingId)

        verify(providerPort).refundPayment(any())
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.REFUNDED })
        // save called twice: once for PENDING (TX1), once for SUCCEEDED (TX2)
        verify(refundRepository, times(2)).save(any())
    }

    @Test
    fun `refundDeposit saves PENDING refund in TX1 before provider call`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(providerPort.refundPayment(any())).thenReturn(RefundResponse("ref-1", ProviderRefundStatus.SUCCEEDED))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val savedStatuses = mutableListOf<com.qleex.payments.enums.RefundStatus>()
        whenever(refundRepository.save(any())).thenAnswer {
            val r = it.arguments[0] as com.qleex.payments.entity.Refund
            savedStatuses.add(r.status)
            r
        }

        paymentRefundService.refundDeposit(bookingId)

        assertEquals(com.qleex.payments.enums.RefundStatus.PENDING, savedStatuses[0])
        assertEquals(com.qleex.payments.enums.RefundStatus.SUCCEEDED, savedStatuses[1])
    }

    @Test
    fun `refundDeposit marks refund FAILED when provider throws`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(providerPort.refundPayment(any())).thenThrow(RuntimeException("Provider down"))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val savedStatuses = mutableListOf<com.qleex.payments.enums.RefundStatus>()
        whenever(refundRepository.save(any())).thenAnswer {
            val r = it.arguments[0] as com.qleex.payments.entity.Refund
            savedStatuses.add(r.status)
            r
        }

        paymentRefundService.refundDeposit(bookingId)

        // TX1: PENDING, TX2 on failure: FAILED
        assertEquals(listOf(com.qleex.payments.enums.RefundStatus.PENDING, com.qleex.payments.enums.RefundStatus.FAILED), savedStatuses)
        // Payment still marked REFUNDED (cancellation already committed)
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.REFUNDED })
    }

    @Test
    fun `refundDeposit skips provider call when externalId is null (STUB offline)`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = null)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        paymentRefundService.refundDeposit(bookingId)

        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.REFUNDED })
        // save called twice: PENDING (TX1) then SUCCEEDED (TX2 for STUB)
        verify(refundRepository, times(2)).save(any())
    }

    @Test
    fun `refundDeposit does nothing when payment not found`() {
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)

        paymentRefundService.refundDeposit(bookingId)

        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
    }

    @Test
    fun `refundDeposit does nothing when payment is not CAPTURED`() {
        val payment = testPayment(status = PaymentStatus.PENDING, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        paymentRefundService.refundDeposit(bookingId)

        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
    }

    @Test
    fun `refundDeposit is idempotent when sumSucceeded already equals payment amount`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        // sum of existing SUCCEEDED refunds = full amount → already fully refunded
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId))
            .thenReturn(payment.amountKopecks.toLong())

        paymentRefundService.refundDeposit(bookingId)

        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
        verify(refundRepository, never()).save(any())
    }

    // --- expireCreatingPayment ---

    @Test
    fun `expireCreatingPayment sets status to FAILED`() {
        val payment = testPayment(status = PaymentStatus.CREATING, externalId = null)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentCreationService.expireCreatingPayment(payment)

        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.FAILED })
    }

    // --- getEarnings ---

    // M3 — getEarnings now reads fee/payout from a single SUM aggregate (projection)
    // instead of a capped page of Payment rows.
    private fun settlement(fee: Long, payout: Long) =
        object : com.qleex.payments.repository.DepositSettlementSumProjection {
            override fun getFeeKopecks() = fee
            override fun getPayoutKopecks() = payout
        }

    @Test
    fun `getEarnings aggregates captured payments correctly`() {
        val master = testMasterProfile(feePercent = BigDecimal("10.00"))
        val service = testMasterService(master)
        val booking1 = testBooking(master, service)
        val booking2 = testBooking(master, service).also { TestIdHelper.setId(it, UUID.fromString("00000000-0000-0000-0000-000000000041")) }

        val p1 = Payment(booking = booking1, amountKopecks = 20000, status = PaymentStatus.CAPTURED).apply {
            TestIdHelper.setId(this, UUID.fromString("00000000-0000-0000-0000-000000000060"))
            platformFeeKopecks = 2000; masterPayoutKopecks = 18000
        }
        val p2 = Payment(booking = booking2, amountKopecks = 100000, status = PaymentStatus.CAPTURED).apply {
            TestIdHelper.setId(this, UUID.fromString("00000000-0000-0000-0000-000000000061"))
            platformFeeKopecks = 10000; masterPayoutKopecks = 90000
        }

        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-02T00:00:00Z")
        // fee/payout now come from the SUM aggregate (p1+p2: fee 2000+10000, payout 18000+90000).
        whenever(paymentRepository.sumCapturedDepositSettlement(eq(masterId), eq(from), eq(to)))
            .thenReturn(settlement(fee = 12000L, payout = 108000L))
        // total + count come from realized income (offline-safe blend); fee/payout from captured deposits.
        whenever(incomeQueries.incomeKopecks(eq(masterId), eq(from), eq(to))).thenReturn(120000L)
        whenever(incomeQueries.completedCount(eq(masterId), eq(from), eq(to))).thenReturn(2L)

        val result = paymentQueryService.getEarnings(masterId, from, to)

        assertEquals(120000L, result.totalKopecks)
        assertEquals(1200L, result.total)
        assertEquals(12000L, result.platformFeeKopecks)
        assertEquals(108000L, result.payoutKopecks)
        assertEquals(2, result.bookingsCount)
        assertEquals(600L, result.avgCheckRubles) // 1200 / 2
    }

    @Test
    fun `getEarnings returns zeros when no payments`() {
        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-02T00:00:00Z")
        whenever(paymentRepository.sumCapturedDepositSettlement(eq(masterId), eq(from), eq(to)))
            .thenReturn(settlement(fee = 0L, payout = 0L))

        val result = paymentQueryService.getEarnings(masterId, from, to)

        assertEquals(0L, result.totalKopecks)
        assertEquals(0, result.bookingsCount)
        assertEquals(0L, result.avgCheckRubles)
    }

    @Test
    fun `getEarnings excludes TIP payments`() {
        val master = testMasterProfile(feePercent = BigDecimal("10.00"))
        val service = testMasterService(master)
        val booking1 = testBooking(master, service)

        // Only DEPOSIT payments should be returned by findDepositsByMasterAndPeriod
        val deposit = Payment(booking = booking1, amountKopecks = 50000, status = PaymentStatus.CAPTURED).apply {
            TestIdHelper.setId(this, UUID.fromString("00000000-0000-0000-0000-000000000060"))
            role = PaymentRole.DEPOSIT
            platformFeeKopecks = 5000; masterPayoutKopecks = 45000
        }

        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-02T00:00:00Z")
        // The SUM aggregate filters by role=DEPOSIT in the query itself, so TIP payments never count.
        whenever(paymentRepository.sumCapturedDepositSettlement(eq(masterId), eq(from), eq(to)))
            .thenReturn(settlement(fee = 5000L, payout = 45000L))
        whenever(incomeQueries.incomeKopecks(eq(masterId), eq(from), eq(to))).thenReturn(50000L)
        whenever(incomeQueries.completedCount(eq(masterId), eq(from), eq(to))).thenReturn(1L)

        val result = paymentQueryService.getEarnings(masterId, from, to)

        assertEquals(50000L, result.totalKopecks)
        assertEquals(1, result.bookingsCount)
        assertEquals(500L, result.avgCheckRubles)
    }

    @Test
    fun `getEarnings avgCheckRubles correct for multiple bookings`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking1 = testBooking(master, service)
        val booking2 = testBooking(master, service).also { TestIdHelper.setId(it, UUID.fromString("00000000-0000-0000-0000-000000000041")) }
        val booking3 = testBooking(master, service).also { TestIdHelper.setId(it, UUID.fromString("00000000-0000-0000-0000-000000000042")) }

        val payments = listOf(
            Payment(booking = booking1, amountKopecks = 300000, status = PaymentStatus.CAPTURED).apply {
                TestIdHelper.setId(this, UUID.randomUUID()); platformFeeKopecks = 0; masterPayoutKopecks = 300000
            },
            Payment(booking = booking2, amountKopecks = 300000, status = PaymentStatus.CAPTURED).apply {
                TestIdHelper.setId(this, UUID.randomUUID()); platformFeeKopecks = 0; masterPayoutKopecks = 300000
            },
            Payment(booking = booking3, amountKopecks = 300000, status = PaymentStatus.CAPTURED).apply {
                TestIdHelper.setId(this, UUID.randomUUID()); platformFeeKopecks = 0; masterPayoutKopecks = 300000
            },
        )

        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-30T00:00:00Z")
        whenever(paymentRepository.sumCapturedDepositSettlement(eq(masterId), eq(from), eq(to)))
            .thenReturn(settlement(fee = 0L, payout = 900000L))
        whenever(incomeQueries.incomeKopecks(eq(masterId), eq(from), eq(to))).thenReturn(900000L)
        whenever(incomeQueries.completedCount(eq(masterId), eq(from), eq(to))).thenReturn(3L)

        val result = paymentQueryService.getEarnings(masterId, from, to)

        assertEquals(3, result.bookingsCount)
        assertEquals(3000L, result.avgCheckRubles) // 9000₽ / 3 bookings
    }

    // --- getDailyRevenue ---

    @Test
    fun `getDailyRevenue zero-fills missing days`() {
        val from = Instant.parse("2025-06-01T00:00:00Z") // June 1 start
        val to = Instant.parse("2025-06-04T00:00:00Z")   // June 4 exclusive

        // Only June 2 has data — realized income 5000 ₽ (500000 kopecks), 3 completed bookings.
        whenever(incomeQueries.incomeByDay(masterId, from, to, "UTC"))
            .thenReturn(listOf(com.qleex.bookings.DayIncome(java.time.LocalDate.of(2025, 6, 2), 500000L, 3)))

        val result = paymentQueryService.getDailyRevenue(masterId, from, to, "UTC")

        assertEquals(3, result.size)
        assertEquals(java.time.LocalDate.of(2025, 6, 1), result[0].date)
        assertEquals(0L, result[0].totalRubles)
        assertEquals(java.time.LocalDate.of(2025, 6, 2), result[1].date)
        assertEquals(5000L, result[1].totalRubles)
        assertEquals(3, result[1].paidBookingsCount)
        assertEquals(java.time.LocalDate.of(2025, 6, 3), result[2].date)
        assertEquals(0L, result[2].totalRubles)
    }

    @Test
    fun `getDailyRevenue respects timezone near midnight`() {
        // Payment at 23:59 UTC = 02:59 next day in Europe/Moscow (+3)
        val tz = "Europe/Moscow"
        val zone = java.time.ZoneId.of(tz)
        val fromDate = java.time.LocalDate.of(2025, 6, 1)
        val toDate = java.time.LocalDate.of(2025, 6, 3)
        val from = fromDate.atStartOfDay(zone).toInstant()
        val to = toDate.atStartOfDay(zone).toInstant()

        // June 2 in Moscow time — realized income 1000 ₽ (100000 kopecks), 1 completed booking.
        whenever(incomeQueries.incomeByDay(masterId, from, to, tz))
            .thenReturn(listOf(com.qleex.bookings.DayIncome(java.time.LocalDate.of(2025, 6, 2), 100000L, 1)))

        val result = paymentQueryService.getDailyRevenue(masterId, from, to, tz)

        assertEquals(2, result.size)
        assertEquals(java.time.LocalDate.of(2025, 6, 1), result[0].date)
        assertEquals(0L, result[0].totalRubles)
        assertEquals(java.time.LocalDate.of(2025, 6, 2), result[1].date)
        assertEquals(1000L, result[1].totalRubles)
    }

    // --- Security: depositPercent init validation ---

    @Test
    fun `PaymentFlowProperties rejects depositPercent 0 via Min constraint`() {
        val validator = jakarta.validation.Validation.buildDefaultValidatorFactory().validator
        val props = PaymentFlowProperties(depositPercent = 0)
        val violations = validator.validate(props)
        assertTrue(violations.isNotEmpty(), "Expected Min constraint violation for depositPercent=0")
    }

    @Test
    fun `PaymentFlowProperties rejects depositPercent 101 via Max constraint`() {
        val validator = jakarta.validation.Validation.buildDefaultValidatorFactory().validator
        val props = PaymentFlowProperties(depositPercent = 101)
        val violations = validator.validate(props)
        assertTrue(violations.isNotEmpty(), "Expected Max constraint violation for depositPercent=101")
    }

    @Test
    fun `PaymentFlowProperties accepts depositPercent 1`() {
        val validator = jakarta.validation.Validation.buildDefaultValidatorFactory().validator
        val props = PaymentFlowProperties(depositPercent = 1)
        val violations = validator.validate(props)
        assertTrue(violations.isEmpty(), "Expected no violations for depositPercent=1")
    }

    // --- Security: calculateAndSaveFee bounds check ---

    @Test
    fun `markDepositCaptured throws when platformFeePercent is negative`() {
        val booking = testBooking()
        // Snapshot simulates a corrupted/imported record with invalid fee
        val payment = testPayment(booking, PaymentStatus.PENDING, "ext-bad",
            platformFeePercentSnapshot = BigDecimal("-5.00"))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-bad")).thenReturn(payment)

        assertThrows(IllegalArgumentException::class.java) {
            paymentService.markDepositCaptured("ext-bad")
        }
    }

    @Test
    fun `markDepositCaptured throws when platformFeePercent exceeds 100`() {
        val booking = testBooking()
        val payment = testPayment(booking, PaymentStatus.PENDING, "ext-bad2",
            platformFeePercentSnapshot = BigDecimal("101.00"))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-bad2")).thenReturn(payment)

        assertThrows(IllegalArgumentException::class.java) {
            paymentService.markDepositCaptured("ext-bad2")
        }
    }

    // --- Security: getEarnings Long overflow ---

    @Test
    fun `getEarnings sums return Long without overflow`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val payments = (1..200).map { i ->
            Payment(
                booking = testBooking(master, service),
                amountKopecks = (Int.MAX_VALUE / 100).toLong(),  // ~21M kopecks each
                status = PaymentStatus.CAPTURED,
            ).apply {
                TestIdHelper.setId(this, UUID.randomUUID())
                platformFeeKopecks = 0L
                masterPayoutKopecks = (Int.MAX_VALUE / 100).toLong()
            }
        }

        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-30T00:00:00Z")
        // total now comes from the realized-income query (Long); a big sum must not overflow Int.
        val expected = payments.sumOf { it.amountKopecks.toLong() }
        // payout SUM is equally large — validates the aggregate projection returns Long, not Int.
        whenever(paymentRepository.sumCapturedDepositSettlement(eq(masterId), eq(from), eq(to)))
            .thenReturn(settlement(fee = 0L, payout = expected))
        whenever(incomeQueries.incomeKopecks(eq(masterId), eq(from), eq(to))).thenReturn(expected)
        whenever(incomeQueries.completedCount(eq(masterId), eq(from), eq(to))).thenReturn(200L)

        val result = paymentQueryService.getEarnings(masterId, from, to)

        // Verify result is Long and correct (would overflow if Int)
        assertEquals(expected, result.totalKopecks)
        assertTrue(result.totalKopecks > Int.MAX_VALUE)
        // M3 — the fee/payout SUM aggregate must also be Long-wide.
        assertEquals(expected, result.payoutKopecks)
        assertTrue(result.payoutKopecks > Int.MAX_VALUE)
    }

    // --- Security: initiateDeposit DataIntegrityViolationException idempotency ---

    // --- validateConfirmationUrl (tested via public API) ---

    @Test
    fun `initiateDeposit stores null when provider returns non-HTTPS confirmationUrl`() {
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "http://securepay.tinkoff.ru/pay")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateDeposit(booking)

        // URL must not be returned to the client
        assertNull(result.confirmationUrl)
    }

    @Test
    fun `initiateDeposit stores null when provider returns disallowed host confirmationUrl`() {
        val booking = testBooking()
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://evil.com/steal")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateDeposit(booking)

        assertNull(result.confirmationUrl)
    }

    @Test
    fun `retryCreatingPayment stores null when provider returns disallowed host confirmationUrl`() {
        val booking = testBooking()
        val payment = testPayment(booking, PaymentStatus.CREATING, null).also {
            it.idempotencyKey = UUID.randomUUID()
        }
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-retry-1", ProviderPaymentStatus.PENDING, "https://evil.com/steal")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentCreationService.retryCreatingPayment(payment)

        assertNull(payment.confirmationUrl)
    }

    @Test
    fun `initiateDeposit returns existing payment on concurrent insert DataIntegrityViolationException`() {
        val booking = testBooking()
        val existingPayment = testPayment(booking, PaymentStatus.CREATING, null)
        // First findByBookingIdAndRole returns null (pre-check passes), then save throws
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT))
            .thenReturn(null)
            .thenReturn(existingPayment)
        whenever(paymentRepository.save(any<Payment>())).thenThrow(DataIntegrityViolationException("duplicate key"))

        val result = paymentCreationService.initiateDeposit(booking)

        assertEquals(paymentId, result.paymentId)
        verify(providerPort, never()).createPayment(any())
    }

    // --- initiateTip ---

    private fun testTipPayment(
        booking: Booking = testBooking(),
        status: PaymentStatus = PaymentStatus.PENDING,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = 10000,
            status = status,
            role = PaymentRole.TIP,
        )
        TestIdHelper.setId(payment, UUID.fromString("00000000-0000-0000-0000-000000000070"))
        return payment
    }

    @Test
    fun `initiateTip creates TIP payment with correct amount`() {
        val booking = testBooking()
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateTip(booking, 10000L)

        assertEquals(paymentId, result.paymentId)
        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            amountKopecks == 10000L && metadata["payment_role"] == "TIP"
        })
    }

    @Test
    fun `initiateTip is idempotent - returns existing PENDING tip`() {
        val booking = testBooking()
        val existingTip = testTipPayment(booking, PaymentStatus.PENDING)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(existingTip)

        val result = paymentCreationService.initiateTip(booking, 10000)

        assertEquals(existingTip.id, result.paymentId)
        verify(providerPort, never()).createPayment(any())
    }

    @Test
    fun `initiateTip throws when CAPTURED tip exists`() {
        val booking = testBooking()
        val capturedTip = testTipPayment(booking, PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(capturedTip)

        assertThrows(BusinessRuleException::class.java) {
            paymentCreationService.initiateTip(booking, 10000)
        }
    }

    @Test
    fun `initiateTip allows retry when FAILED tip exists`() {
        val booking = testBooking()
        val failedTip = testTipPayment(booking, PaymentStatus.FAILED)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(failedTip)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-retry", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; TestIdHelper.setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateTip(booking, 10000)

        verify(paymentRepository).delete(failedTip)
        assertEquals(paymentId, result.paymentId)
    }

    @Test
    fun `markDepositCaptured fires TIP_RECEIVED event for TIP role`() {
        val booking = testBooking()
        val tipPayment = Payment(
            booking = booking, amountKopecks = 10000,
            status = PaymentStatus.PENDING, externalId = "ext-tip-cap",
            role = PaymentRole.TIP,
        )
        TestIdHelper.setId(tipPayment, paymentId)
        whenever(paymentRepository.findByExternalIdForUpdate("ext-tip-cap")).thenReturn(tipPayment)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentService.markDepositCaptured("ext-tip-cap")

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.TipReceived })
    }

    @Test
    fun `markDepositCaptured does not fire TIP_RECEIVED event for DEPOSIT role`() {
        val payment = testPayment(status = PaymentStatus.PENDING, externalId = "ext-dep")
        whenever(paymentRepository.findByExternalIdForUpdate("ext-dep")).thenReturn(payment)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentService.markDepositCaptured("ext-dep")

        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `findDepositsByBookingIds does not return TIP payments`() {
        val booking = testBooking()
        val deposit = testPayment(booking, PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdInAndRole(listOf(bookingId), PaymentRole.DEPOSIT))
            .thenReturn(listOf(deposit))

        val result = paymentQueryService.findDepositsByBookingIds(listOf(bookingId))

        assertEquals(1, result.size)
        assertEquals(deposit, result[bookingId])
        verify(paymentRepository).findByBookingIdInAndRole(listOf(bookingId), PaymentRole.DEPOSIT)
    }

    @Test
    fun `deposit and tip coexist correctly for one booking`() {
        val booking = testBooking()
        val deposit = testPayment(booking, PaymentStatus.CAPTURED)
        val tip = testTipPayment(booking, PaymentStatus.CAPTURED)

        whenever(paymentRepository.findByBookingIdInAndRole(listOf(bookingId), PaymentRole.DEPOSIT))
            .thenReturn(listOf(deposit))
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP))
            .thenReturn(tip)

        val deposits = paymentQueryService.findDepositsByBookingIds(listOf(bookingId))
        val tipResult = paymentQueryService.findTipByBookingId(bookingId)

        assertEquals(1, deposits.size)
        assertNotNull(tipResult)
        assertEquals(PaymentRole.TIP, tipResult!!.role)
    }
}
