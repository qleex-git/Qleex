package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.SavedPaymentMethod
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.SavedPaymentMethodStatus
import com.qleex.payments.provider.CreatePaymentRequest
import com.qleex.payments.provider.CreatePaymentResponse
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PaymentServiceTipFlowTest {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var refundRepository: com.qleex.payments.repository.RefundRepository

    @Mock lateinit var providerPort: PaymentProviderPort

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService

    @Mock lateinit var deviceTrustService: DeviceTrustService

    @Mock lateinit var reconfirmationIntentRepository: PaymentReconfirmationIntentRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var receiptBuilder: PaymentReceiptBuilder

    private val autopayProperties = AutopayProperties()
    private val deviceTrustProperties = DeviceTrustProperties()

    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
    )

    private val noOpTM = object : PlatformTransactionManager {
        override fun getTransaction(def: TransactionDefinition?) = SimpleTransactionStatus()
        override fun commit(status: TransactionStatus) {}
        override fun rollback(status: TransactionStatus) {}
    }

    private lateinit var paymentCreationService: PaymentCreationService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")
    private val savedMethodId = UUID.fromString("00000000-0000-0000-0000-000000000080")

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
        setId(booking, bookingId)
        return booking
    }

    private fun testSavedMethod(): SavedPaymentMethod {
        val method = SavedPaymentMethod(
            user = clientUser,
            providerPaymentMethodId = "pm-provider-123",
            status = SavedPaymentMethodStatus.ACTIVE,
        )
        setId(method, savedMethodId)
        return method
    }

    @BeforeEach
    fun setUp() {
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
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
        )
    }

    @Test
    fun `tip with saved card on trusted device uses autopay`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val tipOptions = TipOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), isNull(), isNull())).thenReturn(true)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateTip(booking, 10000, tipOptions)

        assertTrue(result.autopayCompleted)
        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == "pm-provider-123"
        })
    }

    @Test
    fun `tip with saved card on untrusted device uses redirect`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val tipOptions = TipOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-untrusted",
            userId = clientId,
        )

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-untrusted"), isNull(), isNull())).thenReturn(false)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-2", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateTip(booking, 10000, tipOptions)

        assertFalse(result.autopayCompleted)
        // Redirect flow: no paymentMethodId in request
        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == null
        })
    }

    @Test
    fun `tip kill switch forces redirect`() {
        val killSwitchService = PaymentCreationService(
            paymentRepository = paymentRepository,
            providerPort = providerPort,
            appUrlProperties = appUrlProperties,
            outboxService = outboxService,
            savedPaymentMethodService = savedPaymentMethodService,
            deviceTrustService = deviceTrustService,
            autopayProperties = AutopayProperties(enabled = false),
            deviceTrustProperties = deviceTrustProperties,
            reconfirmationIntentRepository = reconfirmationIntentRepository,
            auditService = auditService,
            meterRegistry = SimpleMeterRegistry(),
            paymentFlowProperties = PaymentFlowProperties(depositPercent = 20, provider = "STUB"),
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
        )

        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val tipOptions = TipOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-3", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = killSwitchService.initiateTip(booking, 10000, tipOptions)

        assertFalse(result.autopayCompleted)
        // Kill switch disabled autopay → redirect, no paymentMethodId
        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == null
        })
        // Device trust check should not even be called when autopay is disabled
        verify(deviceTrustService, never()).isTrustedForSavedPayments(any(), any(), any(), any())
    }

    @Test
    fun `tip without saved card uses standard redirect`() {
        val booking = testBooking()

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-4", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateTip(booking, 10000, TipOptions.NONE)

        assertFalse(result.autopayCompleted)
        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == null
        })
        verify(savedPaymentMethodService, never()).getActiveForUser(any(), any())
    }

    @Test
    fun `tip sends merchantCustomerId`() {
        val booking = testBooking()

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-5", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateTip(booking, 10000)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            merchantCustomerId == clientId.toString()
        })
    }

    @Test
    fun `tip autopay marks used and renews trust`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val tipOptions = TipOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)).thenReturn(null)
        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), isNull(), isNull())).thenReturn(true)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-tip-6", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateTip(booking, 10000, tipOptions)

        verify(savedPaymentMethodService).markUsed(savedMethodId)
        verify(deviceTrustService).renewTrust(clientId, "device-1")
    }
}
