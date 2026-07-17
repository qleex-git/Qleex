package com.qleex.payments.payout

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.MasterPayoutSettings
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.entity.Payout
import com.qleex.payments.payout.enums.PayoutStatus
import com.qleex.payments.payout.enums.VerificationStatus
import com.qleex.payments.payout.repository.MasterPayoutSettingsRepository
import com.qleex.payments.payout.repository.PayoutRepository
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
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class PayoutServiceTest {

    @Mock lateinit var payoutRepository: PayoutRepository

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var settingsRepository: MasterPayoutSettingsRepository

    @Mock lateinit var providerPort: PayoutProviderPort

    @Mock lateinit var encryptionService: PayoutEncryptionService

    @Mock lateinit var auditService: AuditService

    private val meterRegistry = SimpleMeterRegistry()
    private val now = Instant.parse("2026-03-17T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private lateinit var service: PayoutService

    private val properties = PayoutProperties(
        enabled = true,
        provider = "STUB",
        holdHours = 24,
        batchSize = 50,
    )

    @BeforeEach
    fun setUp() {
        service = PayoutService(
            payoutRepository = payoutRepository,
            paymentRepository = paymentRepository,
            settingsRepository = settingsRepository,
            providerPort = providerPort,
            encryptionService = encryptionService,
            auditService = auditService,
            properties = properties,
            meterRegistry = meterRegistry,
            masterRepository = org.mockito.kotlin.mock(),
            userRepository = org.mockito.kotlin.mock(),
            identityRepository = org.mockito.kotlin.mock(),
            lifecycleEmailService = org.mockito.kotlin.mock(),
            clock = clock,
            payoutBatchNotifier = org.mockito.kotlin.mock(),
            appUrlProperties = com.qleex.common.config.AppUrlProperties(
                masterBaseUrl = "https://master.qleex.com",
            ),
        )
    }

    // ─── Test helpers ───────────────────────────────────────────────────

    private val masterUser = testUser(
        id = UUID.fromString("00000000-0000-0000-0000-000000000002"),
        role = Role.MASTER,
    )

    private val clientUser = testUser(
        id = UUID.fromString("00000000-0000-0000-0000-000000000003"),
        role = Role.CLIENT,
    )

    private fun testMasterProfile(): MasterProfile {
        val master = MasterProfile(
            user = masterUser,
            displayName = "Test Master",
            city = "Екатеринбург",
        )
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        return master
    }

    private fun testService(master: MasterProfile): MasterService {
        val svc = MasterService(
            master = master,
            name = "Стрижка",
            durationMinutes = 60,
            priceKopecks = 200000,
        )
        setId(svc, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        return svc
    }

    private fun testBooking(master: MasterProfile, svc: MasterService, status: BookingStatus = BookingStatus.COMPLETED): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = svc,
            startsAt = now.minus(Duration.ofHours(48)),
            endsAt = now.minus(Duration.ofHours(47)),
            status = status,
            servicePriceSnapshotKopecks = 200000,
        )
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000030"))
        return booking
    }

    private fun testPayment(booking: Booking, status: PaymentStatus = PaymentStatus.CAPTURED, capturedAt: Instant? = now.minus(Duration.ofHours(25))): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = 200000,
            status = status,
            role = PaymentRole.DEPOSIT,
        )
        payment.capturedAmountKopecks = 200000
        payment.capturedAt = capturedAt
        payment.platformFeeKopecks = 20000
        payment.masterPayoutKopecks = 180000
        setId(payment, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return payment
    }

    private fun testSettings(master: MasterProfile, verification: VerificationStatus = VerificationStatus.VERIFIED): MasterPayoutSettings {
        val settings = MasterPayoutSettings(master = master)
        settings.method = PayoutMethod.CARD
        settings.cardNumberEncrypted = "encrypted_card"
        settings.verificationStatus = verification
        settings.verifiedAt = now.minus(Duration.ofDays(1))
        setId(settings, UUID.fromString("00000000-0000-0000-0000-000000000050"))
        return settings
    }

    private fun testPayout(payment: Payment, master: MasterProfile, status: PayoutStatus = PayoutStatus.PENDING): Payout {
        val payout = Payout(
            payment = payment,
            master = master,
            masterUser = masterUser,
            grossAmountKopecks = 200000,
            platformFeeKopecks = 20000,
            netAmountKopecks = 180000,
            status = status,
            availableAt = now.minus(Duration.ofHours(1)),
            provider = "STUB",
            providerOperationKey = "payout_${payment.id}",
        )
        setId(payout, UUID.fromString("00000000-0000-0000-0000-000000000060"))
        return payout
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    // ─── createPendingPayouts ───────────────────────────────────────────

    @Test
    fun `createPendingPayouts creates payout for eligible payment`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(any())).thenReturn(null)
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.createPendingPayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.netAmountKopecks == 180000L &&
                this.status == PayoutStatus.PENDING &&
                this.grossAmountKopecks == 200000L
        })
    }

    @Test
    fun `createPendingPayouts skips if booking not COMPLETED`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc, BookingStatus.CONFIRMED)
        val payment = testPayment(booking)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `createPendingPayouts skips if capturedAt is null`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking, capturedAt = null)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `createPendingPayouts skips if settings not found`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(any())).thenReturn(null)
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(null)

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `createPendingPayouts skips if settings not VERIFIED`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master, VerificationStatus.PENDING_REVIEW)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(any())).thenReturn(null)
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `createPendingPayouts skips if payout already exists`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val existingPayout = testPayout(payment, master)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(payment.id!!)).thenReturn(existingPayout)

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `createPendingPayouts skips if availableAt is after now`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        // capturedAt only 1 hour ago — availableAt = capturedAt + 24h = 23h in the future
        val payment = testPayment(booking, capturedAt = now.minus(Duration.ofHours(1)))

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))

        service.createPendingPayouts()

        verify(payoutRepository, never()).save(any<Payout>())
    }

    @Test
    fun `availableAt is capturedAt plus holdHours`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val capturedAt = now.minus(Duration.ofHours(25))
        val payment = testPayment(booking, capturedAt = capturedAt)
        val settings = testSettings(master)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(any())).thenReturn(null)
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.createPendingPayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.availableAt == capturedAt.plus(Duration.ofHours(24))
        })
    }

    @Test
    fun `amount breakdown matches payment fields`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)

        whenever(paymentRepository.findCapturedDepositsWithoutPayout(any(), any())).thenReturn(listOf(payment))
        whenever(payoutRepository.findByPaymentId(any())).thenReturn(null)
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.createPendingPayouts()

        verify(payoutRepository).save(argThat<Payout> {
            grossAmountKopecks == 200000L &&
                platformFeeKopecks == 20000L &&
                netAmountKopecks == 180000L
        })
    }

    // ─── processEligiblePayouts ─────────────────────────────────────────

    @Test
    fun `processEligiblePayouts submits PENDING payouts to provider`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)
        val payout = testPayout(payment, master)

        whenever(payoutRepository.findEligible(eq(PayoutStatus.PENDING), any(), any())).thenReturn(listOf(payout))
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(encryptionService.decrypt("encrypted_card")).thenReturn("1234567890123456")
        whenever(providerPort.submitPayout(any())).thenReturn(
            SubmitPayoutResponse(providerPayoutId = "prov_123", status = ProviderPayoutStatus.SUCCEEDED),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.processEligiblePayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.SUCCEEDED && this.providerPayoutId == "prov_123"
        })
    }

    @Test
    fun `processEligiblePayouts handles PROCESSING status from provider`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)
        val payout = testPayout(payment, master)

        whenever(payoutRepository.findEligible(eq(PayoutStatus.PENDING), any(), any())).thenReturn(listOf(payout))
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(encryptionService.decrypt("encrypted_card")).thenReturn("1234567890123456")
        whenever(providerPort.submitPayout(any())).thenReturn(
            SubmitPayoutResponse(providerPayoutId = "prov_456", status = ProviderPayoutStatus.PROCESSING),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.processEligiblePayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.PROCESSING
        })
    }

    @Test
    fun `processEligiblePayouts handles FAILED status from provider`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)
        val payout = testPayout(payment, master)

        whenever(payoutRepository.findEligible(eq(PayoutStatus.PENDING), any(), any())).thenReturn(listOf(payout))
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(encryptionService.decrypt("encrypted_card")).thenReturn("1234567890123456")
        whenever(providerPort.submitPayout(any())).thenReturn(
            SubmitPayoutResponse(providerPayoutId = "prov_789", status = ProviderPayoutStatus.FAILED),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.processEligiblePayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.FAILED
        })
    }

    @Test
    fun `processEligiblePayouts catches exception and marks FAILED`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val settings = testSettings(master)
        val payout = testPayout(payment, master)

        whenever(payoutRepository.findEligible(eq(PayoutStatus.PENDING), any(), any())).thenReturn(listOf(payout))
        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(encryptionService.decrypt(any())).thenThrow(RuntimeException("Decrypt error"))
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        // Should not throw
        assertDoesNotThrow { service.processEligiblePayouts() }

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.FAILED && this.errorMessage == "Decrypt error"
        })
    }

    // ─── reconcileProcessingPayouts ─────────────────────────────────────

    @Test
    fun `reconcile transitions PROCESSING to SUCCEEDED`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.PROCESSING)
        payout.providerPayoutId = "prov_123"

        whenever(payoutRepository.findProcessing()).thenReturn(listOf(payout))
        whenever(providerPort.getOperationStatus("prov_123")).thenReturn(
            ProviderPayoutStatusResponse(status = ProviderPayoutStatus.SUCCEEDED),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.reconcileProcessingPayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.SUCCEEDED && this.processedAt != null
        })
    }

    @Test
    fun `reconcile transitions PROCESSING to FAILED`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.PROCESSING)
        payout.providerPayoutId = "prov_456"

        whenever(payoutRepository.findProcessing()).thenReturn(listOf(payout))
        whenever(providerPort.getOperationStatus("prov_456")).thenReturn(
            ProviderPayoutStatusResponse(status = ProviderPayoutStatus.FAILED, errorMessage = "Insufficient funds"),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        service.reconcileProcessingPayouts()

        verify(payoutRepository).save(argThat<Payout> {
            this.status == PayoutStatus.FAILED && this.errorMessage == "Insufficient funds"
        })
    }

    // ─── retryFailedPayout ──────────────────────────────────────────────

    @Test
    fun `retry creates new attempt and cancels old`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.FAILED)
        payout.attemptNo = 1

        whenever(payoutRepository.findById(payout.id!!)).thenReturn(Optional.of(payout))
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        val result = service.retryFailedPayout(payout.id!!, masterUser.id!!)

        assertEquals(2, result.attemptNo)
        assertEquals(PayoutStatus.PENDING, result.status)
        assertEquals(PayoutStatus.CANCELLED, payout.status) // old one cancelled

        // Verify save called twice: once for old (CANCELLED), once for new
        verify(payoutRepository, times(2)).save(any<Payout>())
    }

    @Test
    fun `retry forbidden for PROCESSING payout`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.PROCESSING)

        whenever(payoutRepository.findById(payout.id!!)).thenReturn(Optional.of(payout))

        assertThrows(BusinessRuleException::class.java) {
            service.retryFailedPayout(payout.id!!, masterUser.id!!)
        }
    }

    @Test
    fun `retry forbidden for SUCCEEDED payout`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.SUCCEEDED)

        whenever(payoutRepository.findById(payout.id!!)).thenReturn(Optional.of(payout))

        assertThrows(BusinessRuleException::class.java) {
            service.retryFailedPayout(payout.id!!, masterUser.id!!)
        }
    }

    @Test
    fun `retry checks provider status before retrying`() {
        val master = testMasterProfile()
        val svc = testService(master)
        val booking = testBooking(master, svc)
        val payment = testPayment(booking)
        val payout = testPayout(payment, master, PayoutStatus.FAILED)
        payout.providerPayoutId = "prov_already_ok"

        whenever(payoutRepository.findById(payout.id!!)).thenReturn(Optional.of(payout))
        whenever(providerPort.getOperationStatus("prov_already_ok")).thenReturn(
            ProviderPayoutStatusResponse(status = ProviderPayoutStatus.SUCCEEDED),
        )
        whenever(payoutRepository.save(any<Payout>())).thenAnswer { it.arguments[0] }

        assertThrows(BusinessRuleException::class.java) {
            service.retryFailedPayout(payout.id!!, masterUser.id!!)
        }

        // Old payout should be corrected to SUCCEEDED
        assertEquals(PayoutStatus.SUCCEEDED, payout.status)
    }

    @Test
    fun `retry throws NotFoundException for unknown payout`() {
        val unknownId = UUID.randomUUID()
        whenever(payoutRepository.findById(unknownId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            service.retryFailedPayout(unknownId, masterUser.id!!)
        }
    }

    // ─── Settings ───────────────────────────────────────────────────────

    @Test
    fun `settings masking - card`() {
        assertEquals("**** **** **** 3456", PayoutService.maskCard("1234567890123456"))
    }

    @Test
    fun `settings masking - account`() {
        assertEquals("****...5678", PayoutService.maskAccount("12345678901234565678"))
    }

    @Test
    fun `settings masking - phone`() {
        assertEquals("+7***...90", PayoutService.maskPhone("+79001234590"))
    }

    @Test
    fun `settings masking - inn`() {
        assertEquals("12****90", PayoutService.maskInn("12345690"))
    }

    @Test
    fun `validateSettings rejects blank card for CARD method`() {
        val dto = com.qleex.payments.payout.dto.UpdatePayoutSettingsDto(
            method = PayoutMethod.CARD,
            cardNumber = null,
        )

        assertThrows(BusinessRuleException::class.java) {
            service.validateSettingsDto(dto)
        }
    }

    @Test
    fun `validateSettings rejects blank account for BANK_ACCOUNT method`() {
        val dto = com.qleex.payments.payout.dto.UpdatePayoutSettingsDto(
            method = PayoutMethod.BANK_ACCOUNT,
            bankAccount = null,
            bik = null,
        )

        assertThrows(BusinessRuleException::class.java) {
            service.validateSettingsDto(dto)
        }
    }

    @Test
    fun `validateSettings rejects blank phone for SBP method`() {
        val dto = com.qleex.payments.payout.dto.UpdatePayoutSettingsDto(
            method = PayoutMethod.SBP,
            phone = null,
        )

        assertThrows(BusinessRuleException::class.java) {
            service.validateSettingsDto(dto)
        }
    }

    @Test
    fun `validateSettings rejects blank INN for self-employed`() {
        val dto = com.qleex.payments.payout.dto.UpdatePayoutSettingsDto(
            method = PayoutMethod.CARD,
            cardNumber = "1234567890123456",
            isSelfEmployed = true,
            inn = null,
        )

        assertThrows(BusinessRuleException::class.java) {
            service.validateSettingsDto(dto)
        }
    }

    @Test
    fun `updatePayoutSettings encrypts sensitive fields and resets verification`() {
        val master = testMasterProfile()
        val dto = com.qleex.payments.payout.dto.UpdatePayoutSettingsDto(
            method = PayoutMethod.CARD,
            cardNumber = "1234567890123456",
        )

        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(null)
        whenever(encryptionService.encrypt("1234567890123456")).thenReturn("enc_card")
        whenever(encryptionService.decrypt("enc_card")).thenReturn("1234567890123456")
        whenever(settingsRepository.save(any<MasterPayoutSettings>())).thenAnswer { it.arguments[0] }

        val result = service.updatePayoutSettings(master.id!!, masterUser.id!!, dto, master)

        assertEquals(VerificationStatus.PENDING_REVIEW, result.verificationStatus)
        assertEquals("**** **** **** 3456", result.maskedCard)
        verify(settingsRepository).save(argThat<MasterPayoutSettings> {
            this.cardNumberEncrypted == "enc_card" && this.verificationStatus == VerificationStatus.PENDING_REVIEW
        })
    }

    // ─── Admin: verify/reject ───────────────────────────────────────────

    @Test
    fun `verifySettings changes status to VERIFIED`() {
        val master = testMasterProfile()
        val settings = testSettings(master, VerificationStatus.PENDING_REVIEW)

        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(settingsRepository.save(any<MasterPayoutSettings>())).thenAnswer { it.arguments[0] }

        service.verifySettings(master.id!!, masterUser.id!!)

        assertEquals(VerificationStatus.VERIFIED, settings.verificationStatus)
        assertNotNull(settings.verifiedAt)
        assertNull(settings.verificationError)
    }

    @Test
    fun `rejectSettings changes status to REJECTED`() {
        val master = testMasterProfile()
        val settings = testSettings(master, VerificationStatus.PENDING_REVIEW)

        whenever(settingsRepository.findByMasterId(master.id!!)).thenReturn(settings)
        whenever(settingsRepository.save(any<MasterPayoutSettings>())).thenAnswer { it.arguments[0] }

        service.rejectSettings(master.id!!, masterUser.id!!, "Invalid card number")

        assertEquals(VerificationStatus.REJECTED, settings.verificationStatus)
        assertEquals("Invalid card number", settings.verificationError)
    }
}
