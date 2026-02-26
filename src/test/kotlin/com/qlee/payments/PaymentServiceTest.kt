package com.qlee.payments

import com.qlee.bookings.entity.Booking
import com.qlee.bookings.enums.BookingStatus
import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.masters.entity.MasterProfile
import com.qlee.masters.entity.MasterService
import com.qlee.payments.entity.Payment
import com.qlee.payments.enums.PaymentStatus
import com.qlee.payments.repository.PaymentRepository
import com.qlee.testUser
import com.qlee.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.math.BigDecimal
import java.time.Instant
import java.util.*

@ExtendWith(MockitoExtension::class)
class PaymentServiceTest {

    @Mock lateinit var paymentRepository: PaymentRepository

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
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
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
        )
        setId(booking, bookingId)
        return booking
    }

    private fun testPayment(
        booking: Booking = testBooking(),
        status: PaymentStatus = PaymentStatus.PENDING,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = booking.service.priceKopecks,
            status = status,
        )
        setId(payment, paymentId)
        return payment
    }

    @BeforeEach
    fun setUp() {
        paymentService = PaymentService(paymentRepository)
    }

    // --- initiatePayment ---

    @Test
    fun `initiatePayment creates PENDING payment`() {
        val booking = testBooking()

        whenever(paymentRepository.findByBookingId(bookingId)).thenReturn(null)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer {
            val p = it.arguments[0] as Payment
            setId(p, paymentId)
            p
        }

        val result = paymentService.initiatePayment(booking)

        assertEquals(paymentId, result.id)
        assertEquals(200000, result.amountKopecks)
        assertEquals(2000, result.amount)
        assertEquals(PaymentStatus.PENDING, result.status)
        assertEquals(bookingId, result.bookingId)
    }

    @Test
    fun `initiatePayment throws when payment already exists`() {
        val booking = testBooking()
        val existingPayment = testPayment(booking)

        whenever(paymentRepository.findByBookingId(bookingId)).thenReturn(existingPayment)

        assertThrows(BusinessRuleException::class.java) {
            paymentService.initiatePayment(booking)
        }
    }

    // --- capturePayment ---

    @Test
    fun `capturePayment changes status to CAPTURED`() {
        val payment = testPayment(status = PaymentStatus.PENDING)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val result = paymentService.capturePayment(paymentId)

        assertEquals(PaymentStatus.CAPTURED, result.status)
    }

    @Test
    fun `capturePayment throws on FAILED status`() {
        val payment = testPayment(status = PaymentStatus.FAILED)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))

        assertThrows(BusinessRuleException::class.java) {
            paymentService.capturePayment(paymentId)
        }
    }

    // --- refundPayment ---

    @Test
    fun `refundPayment changes status to REFUNDED`() {
        val payment = testPayment(status = PaymentStatus.CAPTURED)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val result = paymentService.refundPayment(paymentId)

        assertEquals(PaymentStatus.REFUNDED, result.status)
    }

    // --- Platform fee ---

    @Test
    fun `capturePayment computes 10 percent fee from 1000 rub`() {
        val master = testMasterProfile().apply { platformFeePercent = BigDecimal("10.00") }
        val service = testMasterService(master).apply {
            val f = MasterService::class.java.getDeclaredField("priceKopecks")
            f.isAccessible = true
            f.set(this, 100000) // 1000 rub
        }
        val booking = testBooking(master = master, service = service)
        val payment = testPayment(booking = booking, status = PaymentStatus.PENDING)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val result = paymentService.capturePayment(paymentId)

        assertEquals(PaymentStatus.CAPTURED, result.status)
        assertEquals(10000, result.platformFeeKopecks)     // 10% of 100000
        assertEquals(90000, result.masterPayoutKopecks)     // 100000 - 10000
    }

    @Test
    fun `capturePayment computes zero fee when percent is zero`() {
        val master = testMasterProfile() // platformFeePercent defaults to BigDecimal.ZERO
        val booking = testBooking(master = master)
        val payment = testPayment(booking = booking, status = PaymentStatus.PENDING)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val result = paymentService.capturePayment(paymentId)

        assertEquals(0, result.platformFeeKopecks)
        assertEquals(200000, result.masterPayoutKopecks)    // full amount
    }

    // --- getEarnings ---

    @Test
    fun `getEarnings sums captured payments for master`() {
        val master = testMasterProfile().apply { platformFeePercent = java.math.BigDecimal("10.00") }
        val service = testMasterService(master)
        val booking1 = testBooking(master = master, service = service)
        val booking2 = testBooking(master = master, service = service).also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000041"))
        }

        val payment1 = testPayment(booking = booking1, status = PaymentStatus.CAPTURED).apply {
            platformFeeKopecks = 20000; masterPayoutKopecks = 180000
        }
        val payment2 = Payment(
            booking = booking2,
            amountKopecks = 100000,
            status = PaymentStatus.CAPTURED,
        ).apply {
            setId(this, UUID.fromString("00000000-0000-0000-0000-000000000061"))
            platformFeeKopecks = 10000; masterPayoutKopecks = 90000
        }

        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-02T00:00:00Z")

        whenever(paymentRepository.findByMasterIdAndStatusAndPeriod(masterId, PaymentStatus.CAPTURED, from, to))
            .thenReturn(listOf(payment1, payment2))

        val result = paymentService.getEarnings(masterId, from, to)

        assertEquals(300000, result.totalKopecks)
        assertEquals(3000, result.total)
        assertEquals(30000, result.platformFeeKopecks)
        assertEquals(300, result.platformFee)
        assertEquals(270000, result.payoutKopecks)
        assertEquals(2700, result.payout)
        assertEquals(2, result.bookingsCount)
    }

    @Test
    fun `getEarnings returns zeros when no payments`() {
        val from = Instant.parse("2025-06-01T00:00:00Z")
        val to = Instant.parse("2025-06-02T00:00:00Z")

        whenever(paymentRepository.findByMasterIdAndStatusAndPeriod(masterId, PaymentStatus.CAPTURED, from, to))
            .thenReturn(emptyList())

        val result = paymentService.getEarnings(masterId, from, to)

        assertEquals(0, result.totalKopecks)
        assertEquals(0, result.total)
        assertEquals(0, result.bookingsCount)
    }

    @Test
    fun `capturePayment saves fee to payment entity`() {
        val master = testMasterProfile().apply { platformFeePercent = BigDecimal("15.00") }
        val booking = testBooking(master = master)
        val payment = testPayment(booking = booking, status = PaymentStatus.PENDING)

        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        paymentService.capturePayment(paymentId)

        verify(paymentRepository).save(argThat<Payment> {
            platformFeeKopecks == 30000 &&       // 15% of 200000
                masterPayoutKopecks == 170000 &&  // 200000 - 30000
                status == PaymentStatus.CAPTURED
        })
    }
}
