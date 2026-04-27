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
import com.qleex.payments.enums.*
import com.qleex.payments.provider.*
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
class PaymentServiceDepositFlowTest {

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

    private fun testMasterProfile(feePercent: BigDecimal = BigDecimal.ZERO): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        profile.platformFeePercent = feePercent
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile(), priceKopecks: Long = 100000L): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = priceKopecks, durationMinutes = 60)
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
        val m = SavedPaymentMethod(
            user = clientUser,
            providerPaymentMethodId = "pm-test-123",
            status = SavedPaymentMethodStatus.ACTIVE,
            bindingSource = BindingSource.PAYMENT,
            cardType = "Visa",
            cardLast4 = "4242",
        )
        setId(m, savedMethodId)
        return m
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

    // --- 1. Deposit with saved card on trusted device uses autopay flow ---

    @Test
    fun `deposit with saved card on trusted device uses autopay flow`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(true)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateDeposit(booking, options)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == "pm-test-123"
        })
        assertTrue(result.autopayCompleted)
    }

    // --- 2. Deposit autopay returns autopayCompleted true on SUCCEEDED ---

    @Test
    fun `deposit autopay returns autopayCompleted true on SUCCEEDED`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(true)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        val result = paymentCreationService.initiateDeposit(booking, options)

        assertTrue(result.autopayCompleted)
        assertFalse(result.requiresReconfirmation)
    }

    // --- 3. Deposit autopay marks used and renews trust ---

    @Test
    fun `deposit autopay marks used and renews trust`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(true)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking, options)

        verify(savedPaymentMethodService).markUsed(savedMethodId)
        verify(deviceTrustService).renewTrust(clientId, "device-1")
    }

    // --- 4. Deposit autopay logs AUTOPAY_ATTEMPTED and AUTOPAY_SUCCEEDED ---

    @Test
    fun `deposit autopay logs AUTOPAY_ATTEMPTED and AUTOPAY_SUCCEEDED`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(true)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking, options)

        verify(auditService).log(eq("AUTOPAY_ATTEMPTED"), anyOrNull(), eq("PAYMENT"), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        verify(auditService).log(eq("AUTOPAY_SUCCEEDED"), anyOrNull(), eq("PAYMENT"), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    // --- 5. Deposit with saved card on untrusted device uses reconfirmation flow ---

    private fun mockReconfirmationSaveAndFind() {
        var savedIntent: Any? = null
        whenever(reconfirmationIntentRepository.save(any())).thenAnswer {
            val intent = it.arguments[0]
            setId(intent, UUID.fromString("00000000-0000-0000-0000-000000000090"))
            savedIntent = intent
            intent
        }
        whenever(reconfirmationIntentRepository.findById(any())).thenAnswer {
            java.util.Optional.ofNullable(savedIntent)
        }
    }

    @Test
    fun `deposit with saved card on untrusted device uses reconfirmation flow`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(false)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        val result = paymentCreationService.initiateDeposit(booking, options)

        assertTrue(result.requiresReconfirmation)
        assertFalse(result.autopayCompleted)
    }

    // --- 6. Deposit reconfirmation creates intent ---

    @Test
    fun `deposit reconfirmation creates intent`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(false)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        paymentCreationService.initiateDeposit(booking, options)

        verify(reconfirmationIntentRepository).save(any())
    }

    // --- 7. Deposit reconfirmation returns requiresReconfirmation true ---

    @Test
    fun `deposit reconfirmation returns requiresReconfirmation true`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(false)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        val result = paymentCreationService.initiateDeposit(booking, options)

        assertTrue(result.requiresReconfirmation)
        assertNotNull(result.reconfirmationIntentId)
    }

    // --- 8. Deposit reconfirmation logs CARD_RECONFIRMATION_REQUIRED ---

    @Test
    fun `deposit reconfirmation logs CARD_RECONFIRMATION_REQUIRED`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(false)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        paymentCreationService.initiateDeposit(booking, options)

        verify(auditService).log(eq("CARD_RECONFIRMATION_REQUIRED"), anyOrNull(), eq("PAYMENT"), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    // --- 9. Deposit with savePaymentMethod uses redirect save flow ---

    @Test
    fun `deposit with savePaymentMethod uses redirect save flow`() {
        val booking = testBooking()
        val options = DepositOptions(savePaymentMethod = true)

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking, options)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            savePaymentMethod == true
        })
    }

    // --- 10. Deposit without saved card uses plain redirect ---

    @Test
    fun `deposit without saved card uses plain redirect`() {
        val booking = testBooking()

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            paymentMethodId == null && savePaymentMethod == false
        })
    }

    // --- 11. Deposit kill switch forces reconfirmation even on trusted device ---

    @Test
    fun `deposit kill switch forces reconfirmation even on trusted device`() {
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
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        val result = killSwitchService.initiateDeposit(booking, options)

        assertTrue(result.requiresReconfirmation)
        assertFalse(result.autopayCompleted)
        // isTrustedForSavedPayments should never be called when kill switch is off
        verify(deviceTrustService, never()).isTrustedForSavedPayments(any(), any(), anyOrNull(), anyOrNull())
    }

    // --- 12. Deposit sends merchantCustomerId to provider ---

    @Test
    fun `deposit sends merchantCustomerId to provider`() {
        val booking = testBooking()

        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }

        paymentCreationService.initiateDeposit(booking)

        verify(providerPort).createPayment(argThat<CreatePaymentRequest> {
            merchantCustomerId == clientId.toString()
        })
    }

    // --- 13. Deposit without deviceId for saved card uses reconfirmation ---

    @Test
    fun `deposit without deviceId for saved card uses reconfirmation`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = null,
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.PENDING, "https://securepay.tinkoff.ru/pay/test")
        )
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment; setId(p, paymentId); p
        }
        mockReconfirmationSaveAndFind()

        val result = paymentCreationService.initiateDeposit(booking, options)

        assertTrue(result.requiresReconfirmation)
        assertFalse(result.autopayCompleted)
        verify(deviceTrustService, never()).isTrustedForSavedPayments(any(), any(), anyOrNull(), anyOrNull())
    }

    // --- 14. DepositOptions validates no save when using saved card ---

    @Test
    fun `DepositOptions validates no save when using saved card`() {
        assertThrows(IllegalArgumentException::class.java) {
            DepositOptions(
                savedPaymentMethodId = savedMethodId,
                savePaymentMethod = true,
                userId = clientId,
            )
        }
    }

    // --- 15. DepositOptions validates userId required for saved card ---

    @Test
    fun `DepositOptions validates userId required for saved card`() {
        assertThrows(IllegalArgumentException::class.java) {
            DepositOptions(
                savedPaymentMethodId = savedMethodId,
                userId = null,
            )
        }
    }

    // --- 16. Deposit with saved card stores savedPaymentMethod on payment ---

    @Test
    fun `deposit with saved card stores savedPaymentMethod on payment`() {
        val booking = testBooking()
        val savedMethod = testSavedMethod()
        val options = DepositOptions(
            savedPaymentMethodId = savedMethodId,
            deviceId = "device-1",
            userId = clientId,
        )

        whenever(savedPaymentMethodService.getActiveForUser(clientId, savedMethodId)).thenReturn(savedMethod)
        whenever(deviceTrustService.isTrustedForSavedPayments(eq(clientId), eq("device-1"), anyOrNull(), anyOrNull())).thenReturn(true)
        whenever(paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)
        whenever(providerPort.createPayment(any())).thenReturn(
            CreatePaymentResponse("ext-1", ProviderPaymentStatus.SUCCEEDED, null)
        )

        val savedPayments = mutableListOf<Payment>()
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            setId(p, paymentId)
            savedPayments.add(p)
            p
        }

        paymentCreationService.initiateDeposit(booking, options)

        // The first save (CREATING) should already have the savedPaymentMethod set
        assertTrue(savedPayments.isNotEmpty())
        assertEquals(savedMethod, savedPayments.first().savedPaymentMethod)
    }
}
