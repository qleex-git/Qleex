package com.qleex.promo

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.entity.PromoUsage
import com.qleex.promo.enums.*
import com.qleex.promo.repository.PromoCodeRepository
import com.qleex.promo.repository.PromoUsageRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PromoCodeServiceTest {

    @Mock lateinit var promoCodeRepository: PromoCodeRepository

    @Mock lateinit var promoUsageRepository: PromoUsageRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var auditService: AuditService

    private lateinit var service: PromoCodeService

    private val fixedInstant = Instant.parse("2025-06-01T12:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val promoId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testPromo(
        code: String = "FRIEND10",
        type: PromoCodeType = PromoCodeType.REFERRAL_FRIEND,
        discountType: DiscountType = DiscountType.PERCENT,
        discountValue: Long = 10,
        discountCapKopecks: Long? = null,
        minOrderKopecks: Long = 100_000L,
        maxUsesTotal: Int? = null,
        maxUsesPerUser: Int = 1,
        status: PromoCodeStatus = PromoCodeStatus.ACTIVE,
        owner: com.qleex.users.entity.User? = null,
        validFrom: Instant = Instant.parse("2025-01-01T00:00:00Z"),
        validUntil: Instant? = null,
    ): PromoCode {
        val promo = PromoCode(
            code = code, type = type, discountType = discountType,
            discountValue = discountValue, discountCapKopecks = discountCapKopecks,
            minOrderKopecks = minOrderKopecks, maxUsesTotal = maxUsesTotal,
            maxUsesPerUser = maxUsesPerUser, status = status, owner = owner,
            validFrom = validFrom, validUntil = validUntil,
        )
        setId(promo, promoId)
        return promo
    }

    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val clientUser = testUser(id = userId, role = Role.CLIENT)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(): MasterService {
        val ms = MasterService(master = testMasterProfile(), name = "Haircut", priceKopecks = 200_000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(): Booking {
        val booking = Booking(
            client = clientUser, master = testMasterProfile(),
            service = testMasterService(),
            startsAt = Instant.parse("2025-06-01T14:00:00Z"),
            endsAt = Instant.parse("2025-06-01T15:00:00Z"),
            status = BookingStatus.PENDING,
            paymentMode = PaymentMode.FULL_CARD,
            servicePriceSnapshotKopecks = 200_000,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        service = PromoCodeService(
            promoCodeRepository, promoUsageRepository,
            masterServiceRepository, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
        lenient().whenever(promoUsageRepository.countEffectiveUses(any())).thenReturn(0L)
        lenient().whenever(promoUsageRepository.countEffectiveUsesByUser(any(), any())).thenReturn(0L)
        lenient().whenever(masterServiceRepository.findByIdAndMasterId(any(), any())).thenReturn(testMasterService())
    }

    // --- validate ---

    @Test
    fun `validate returns valid for active promo code`() {
        val promo = testPromo()
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertTrue(result.valid)
        assertEquals(200, result.discountRubles) // 10% of 2000₽
        assertNull(result.reasonCode)
    }

    @Test
    fun `validate returns NOT_FOUND for unknown code`() {
        whenever(promoCodeRepository.findByCode("UNKNOWN")).thenReturn(null)

        val result = service.validate(userId, "UNKNOWN", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.NOT_FOUND, result.reasonCode)
    }

    @Test
    fun `validate returns DISABLED for disabled code`() {
        val promo = testPromo(status = PromoCodeStatus.DISABLED)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.DISABLED, result.reasonCode)
    }

    @Test
    fun `validate returns EXPIRED for expired code`() {
        val promo = testPromo(validUntil = Instant.parse("2025-05-01T00:00:00Z"))
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.EXPIRED, result.reasonCode)
    }

    @Test
    fun `validate returns NOT_ACTIVE_YET for future validFrom`() {
        val promo = testPromo(validFrom = Instant.parse("2025-12-01T00:00:00Z"))
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.NOT_ACTIVE_YET, result.reasonCode)
    }

    @Test
    fun `validate returns SELF_USE_NOT_ALLOWED for own REFERRAL_FRIEND code`() {
        val owner = testUser(id = userId, role = Role.CLIENT)
        val promo = testPromo(type = PromoCodeType.REFERRAL_FRIEND, owner = owner)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.SELF_USE_NOT_ALLOWED, result.reasonCode)
    }

    @Test
    fun `validate returns FULL_CARD_REQUIRED for DEPOSIT_PLUS_CASH`() {
        val promo = testPromo()
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.DEPOSIT_PLUS_CASH)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.FULL_CARD_REQUIRED, result.reasonCode)
    }

    @Test
    fun `validate returns MAX_USES_REACHED when total uses exceeded`() {
        val promo = testPromo(maxUsesTotal = 5)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)
        whenever(promoUsageRepository.countEffectiveUses(promoId)).thenReturn(5L) // override lenient

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.MAX_USES_REACHED, result.reasonCode)
    }

    @Test
    fun `validate returns ALREADY_USED when per-user limit exceeded`() {
        val promo = testPromo(maxUsesPerUser = 1)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)
        whenever(promoUsageRepository.countEffectiveUsesByUser(promoId, userId)).thenReturn(1L) // override lenient

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.ALREADY_USED, result.reasonCode)
    }

    @Test
    fun `validate returns MIN_ORDER_NOT_MET when price too low`() {
        val promo = testPromo(minOrderKopecks = 500_000) // 5000₽ minimum
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.MIN_ORDER_NOT_MET, result.reasonCode)
    }

    @Test
    fun `validate normalizes code to uppercase`() {
        val promo = testPromo()
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "friend10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertTrue(result.valid)
    }

    @Test
    fun `validate skips payment mode check when paymentMode is null`() {
        val promo = testPromo()
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, null)

        assertTrue(result.valid)
    }

    @Test
    fun `validate boundary - validUntil equals now is expired`() {
        val promo = testPromo(validUntil = fixedInstant) // exactly now
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId)

        assertFalse(result.valid)
        assertEquals(PromoValidationFailure.EXPIRED, result.reasonCode)
    }

    @Test
    fun `validate boundary - minOrder equals price is valid`() {
        val promo = testPromo(minOrderKopecks = 200_000) // exactly 2000₽
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertTrue(result.valid)
    }

    // --- calculateDiscount ---

    @Test
    fun `calculateDiscount percent with cap`() {
        val promo = testPromo(discountType = DiscountType.PERCENT, discountValue = 20, discountCapKopecks = 30_000)
        // 20% of 200000 = 40000, capped to 30000
        assertEquals(30_000, service.calculateDiscount(promo, 200_000))
    }

    @Test
    fun `calculateDiscount percent no cap`() {
        val promo = testPromo(discountType = DiscountType.PERCENT, discountValue = 20)
        // 20% of 200000 = 40000
        assertEquals(40_000, service.calculateDiscount(promo, 200_000))
    }

    @Test
    fun `calculateDiscount fixed amount`() {
        val promo = testPromo(discountType = DiscountType.FIXED, discountValue = 50_000)
        assertEquals(50_000, service.calculateDiscount(promo, 200_000))
    }

    @Test
    fun `calculateDiscount fixed exceeds price returns price`() {
        val promo = testPromo(discountType = DiscountType.FIXED, discountValue = 300_000)
        assertEquals(200_000, service.calculateDiscount(promo, 200_000))
    }

    @Test
    fun `calculateDiscount percent 100 returns full price`() {
        val promo = testPromo(discountType = DiscountType.PERCENT, discountValue = 100)
        assertEquals(200_000, service.calculateDiscount(promo, 200_000))
    }

    // --- applyToBooking ---

    @Test
    fun `applyToBooking creates usage and returns result`() {
        val promo = testPromo()
        val booking = testBooking()
        whenever(promoCodeRepository.findByCodeForUpdate("FRIEND10")).thenReturn(promo)
        whenever(promoUsageRepository.save(any<PromoUsage>())).thenAnswer { it.arguments[0] }

        val result = service.applyToBooking(userId, "friend10", booking, 200_000L)

        assertEquals(20_000L, result.discountKopecks) // 10% of 200000
        assertEquals(promo, result.promoCode)
        verify(promoUsageRepository).save(argThat<PromoUsage> {
            discountKopecks == 20_000L && status == PromoUsageStatus.APPLIED
        })
        verify(auditService).log(
            eq("PROMO_CODE_APPLIED"), eq(userId),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `applyToBooking throws for invalid code`() {
        whenever(promoCodeRepository.findByCodeForUpdate("INVALID")).thenReturn(null)

        assertThrows(BusinessRuleException::class.java) {
            service.applyToBooking(userId, "INVALID", testBooking(), 200_000)
        }
    }

    @Test
    fun `applyToBooking requires persisted booking`() {
        val booking = Booking(
            client = clientUser, master = testMasterProfile(),
            service = testMasterService(),
            startsAt = Instant.parse("2025-06-01T14:00:00Z"),
            endsAt = Instant.parse("2025-06-01T15:00:00Z"),
        )
        // booking.id is null — not persisted

        assertThrows(IllegalArgumentException::class.java) {
            service.applyToBooking(userId, "FRIEND10", booking, 200_000)
        }
    }

    // --- returnOnCancel ---

    @Test
    fun `returnOnCancel changes APPLIED to RETURNED`() {
        val promo = testPromo()
        val usage = PromoUsage(
            promoCode = promo, user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.APPLIED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)
        whenever(promoUsageRepository.save(any<PromoUsage>())).thenAnswer { it.arguments[0] }

        service.returnOnCancel(bookingId, "VoidAuth")

        assertEquals(PromoUsageStatus.RETURNED, usage.status)
        verify(auditService).log(
            eq("PROMO_CODE_RETURNED"), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `returnOnCancel is no-op for CONSUMED`() {
        val usage = PromoUsage(
            promoCode = testPromo(), user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.CONSUMED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)

        service.returnOnCancel(bookingId)

        assertEquals(PromoUsageStatus.CONSUMED, usage.status)
        verify(promoUsageRepository, never()).save(any())
    }

    @Test
    fun `returnOnCancel is no-op for RETURNED`() {
        val usage = PromoUsage(
            promoCode = testPromo(), user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.RETURNED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)

        service.returnOnCancel(bookingId)

        verify(promoUsageRepository, never()).save(any())
    }

    @Test
    fun `returnOnCancel is no-op when no usage`() {
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(null)

        service.returnOnCancel(bookingId)

        verify(promoUsageRepository, never()).save(any())
    }

    // --- markConsumed ---

    @Test
    fun `markConsumed changes APPLIED to CONSUMED`() {
        val usage = PromoUsage(
            promoCode = testPromo(), user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.APPLIED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)
        whenever(promoUsageRepository.save(any<PromoUsage>())).thenAnswer { it.arguments[0] }

        service.markConsumed(bookingId)

        assertEquals(PromoUsageStatus.CONSUMED, usage.status)
    }

    @Test
    fun `markConsumed is no-op for RETURNED`() {
        val usage = PromoUsage(
            promoCode = testPromo(), user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.RETURNED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)

        service.markConsumed(bookingId)

        assertEquals(PromoUsageStatus.RETURNED, usage.status)
        verify(promoUsageRepository, never()).save(any())
    }

    @Test
    fun `markConsumed is no-op for CONSUMED`() {
        val usage = PromoUsage(
            promoCode = testPromo(), user = clientUser,
            booking = testBooking(), discountKopecks = 20_000,
            status = PromoUsageStatus.CONSUMED,
        )
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(usage)

        service.markConsumed(bookingId)

        verify(promoUsageRepository, never()).save(any())
    }

    @Test
    fun `markConsumed is no-op when no usage`() {
        whenever(promoUsageRepository.findByBookingId(bookingId)).thenReturn(null)

        service.markConsumed(bookingId)

        verify(promoUsageRepository, never()).save(any())
    }

    // --- getBestForUser ---

    @Test
    fun `getBestForUser returns best discount among personal and global`() {
        val personal = testPromo(code = "PERSONAL", discountType = DiscountType.PERCENT, discountValue = 10)
        val global = testPromo(code = "GLOBAL20", discountType = DiscountType.PERCENT, discountValue = 20)
        setId(global, UUID.fromString("00000000-0000-0000-0000-000000000060"))

        whenever(promoCodeRepository.findAllByOwnerIdAndStatus(userId, PromoCodeStatus.ACTIVE)).thenReturn(listOf(personal))
        whenever(promoCodeRepository.findActiveGlobalCodes(any())).thenReturn(listOf(global))
        whenever(promoCodeRepository.findByCode("PERSONAL")).thenReturn(personal)
        whenever(promoCodeRepository.findByCode("GLOBAL20")).thenReturn(global)

        val result = service.getBestForUser(userId, serviceId, masterId)

        assertNotNull(result)
        assertEquals(400, result!!.discountRubles) // 20% of 2000₽ = 400₽
        assertEquals("GLOBAL20", result.code)
    }

    @Test
    fun `getBestForUser returns null for non-FULL_CARD`() {
        val result = service.getBestForUser(userId, serviceId, masterId, PaymentMode.DEPOSIT_PLUS_CASH)

        assertNull(result)
    }

    @Test
    fun `getBestForUser returns null when no valid codes`() {
        whenever(promoCodeRepository.findAllByOwnerIdAndStatus(userId, PromoCodeStatus.ACTIVE)).thenReturn(emptyList())
        whenever(promoCodeRepository.findActiveGlobalCodes(any())).thenReturn(emptyList())

        val result = service.getBestForUser(userId, serviceId, masterId)

        assertNull(result)
    }

    // --- cap counting ---

    @Test
    fun `cap counting excludes RETURNED usages`() {
        val promo = testPromo(maxUsesTotal = 2)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)
        whenever(promoUsageRepository.countEffectiveUses(promoId)).thenReturn(1L) // override lenient

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertTrue(result.valid)
    }

    @Test
    fun `per-user cap counting excludes RETURNED`() {
        val promo = testPromo(maxUsesPerUser = 2)
        whenever(promoCodeRepository.findByCode("FRIEND10")).thenReturn(promo)
        whenever(promoUsageRepository.countEffectiveUsesByUser(promoId, userId)).thenReturn(1L) // override lenient

        val result = service.validate(userId, "FRIEND10", serviceId, masterId, PaymentMode.FULL_CARD)

        assertTrue(result.valid)
    }
}
