package com.qleex.referral

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.enums.PromoCodeType
import com.qleex.promo.repository.PromoCodeRepository
import com.qleex.referral.entity.Referral
import com.qleex.referral.enums.ReferralStatus
import com.qleex.referral.repository.ReferralRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.dao.DataIntegrityViolationException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ReferralServiceTest {

    @Mock lateinit var referralRepository: ReferralRepository

    @Mock lateinit var promoCodeRepository: PromoCodeRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var paymentsFeatureFlag: PaymentsFeatureFlag

    @Mock lateinit var auditService: AuditService

    private lateinit var service: ReferralService

    private val fixedInstant = Instant.parse("2025-06-01T12:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val inviteeId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val referrerId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val promoId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val referralId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    // Registered 1h before "now" → comfortably inside the 72h claim window.
    private val invitee = testUser(id = inviteeId, role = Role.CLIENT, createdAt = Instant.parse("2025-06-01T11:00:00Z"))
    private val referrer = testUser(id = referrerId, role = Role.CLIENT, createdAt = Instant.parse("2025-01-01T00:00:00Z"))
    private val masterUser = testUser(id = masterId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun friendPromo(
        code: String = "FRIEND7X",
        owner: com.qleex.users.entity.User? = referrer,
        type: PromoCodeType = PromoCodeType.REFERRAL_FRIEND,
        status: PromoCodeStatus = PromoCodeStatus.ACTIVE,
    ): PromoCode {
        val promo = PromoCode(
            code = code, type = type, discountType = DiscountType.PERCENT,
            discountValue = 10, minOrderKopecks = 100_000L, owner = owner, status = status,
            validFrom = Instant.parse("2025-01-01T00:00:00Z"),
        )
        setId(promo, promoId)
        return promo
    }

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

    private fun testBooking(
        status: BookingStatus = BookingStatus.COMPLETED,
        priceKopecks: Long = 200_000,
    ): Booking {
        val booking = Booking(
            client = invitee, master = testMasterProfile(), service = testMasterService(),
            startsAt = Instant.parse("2025-06-01T09:00:00Z"),
            endsAt = Instant.parse("2025-06-01T10:00:00Z"),
            status = status,
            paymentMode = PaymentMode.FULL_CARD,
            servicePriceSnapshotKopecks = priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    private fun attributedReferral(status: ReferralStatus = ReferralStatus.ATTRIBUTED): Referral {
        val referral = Referral(
            referrer = referrer,
            invitee = invitee,
            invitePromoCode = friendPromo(),
            status = status,
            attributedAt = Instant.parse("2025-06-01T11:30:00Z"),
        )
        setId(referral, referralId)
        return referral
    }

    @BeforeEach
    fun setUp() {
        service = ReferralService(
            referralRepository, promoCodeRepository, bookingRepository,
            paymentsFeatureFlag, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(),
            AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            ReferralProperties(enabled = true),
            fixedClock,
        )
    }

    private fun disable() {
        service = ReferralService(
            referralRepository, promoCodeRepository, bookingRepository,
            paymentsFeatureFlag, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(),
            AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            ReferralProperties(enabled = false),
            fixedClock,
        )
    }

    private fun assertCode(expected: ErrorCode, block: () -> Unit) {
        val ex = assertThrows(BusinessRuleException::class.java) { block() }
        assertEquals(expected, ex.errorCode)
    }

    // --- feature flag ---

    @Test
    fun `claim is unavailable when feature disabled`() {
        disable()
        assertCode(ErrorCode.REFERRAL_DISABLED) { service.claim(invitee, "FRIEND7X") }
    }

    @Test
    fun `myReferral is unavailable when feature disabled`() {
        disable()
        assertCode(ErrorCode.REFERRAL_DISABLED) { service.myReferral(invitee) }
    }

    // --- claim ---

    @Test
    fun `claim rejects own referral code`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        // owner == caller — a distinct lifecycle moment from PromoCodeService.SELF_USE_NOT_ALLOWED,
        // which fires at booking time. Here we refuse to even create the attribution row.
        whenever(promoCodeRepository.findByCode("SELFCODE")).thenReturn(friendPromo(code = "SELFCODE", owner = invitee))

        assertCode(ErrorCode.REFERRAL_SELF_CLAIM) { service.claim(invitee, "SELFCODE") }
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `claim rejects a second claim by the same invitee`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(attributedReferral())

        assertCode(ErrorCode.REFERRAL_ALREADY_CLAIMED) { service.claim(invitee, "FRIEND7X") }
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `claim rejects a user older than the claim window`() {
        val stale = testUser(id = inviteeId, role = Role.CLIENT, createdAt = Instant.parse("2025-05-01T00:00:00Z"))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)

        assertCode(ErrorCode.REFERRAL_WINDOW_EXPIRED) { service.claim(stale, "FRIEND7X") }
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `claim rejects a user who already has a completed booking`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(1L)

        assertCode(ErrorCode.REFERRAL_NOT_ELIGIBLE) { service.claim(invitee, "FRIEND7X") }
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `claim rejects an unknown code`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        whenever(promoCodeRepository.findByCode("NOPE123")).thenReturn(null)

        assertCode(ErrorCode.REFERRAL_CODE_INVALID) { service.claim(invitee, "NOPE123") }
    }

    @Test
    fun `claim rejects a malformed code without touching the database`() {
        assertCode(ErrorCode.REFERRAL_CODE_INVALID) { service.claim(invitee, "!!") }
        verify(promoCodeRepository, never()).findByCode(any())
    }

    @Test
    fun `claim rejects a non-referral promo code`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        whenever(promoCodeRepository.findByCode("MARCH20"))
            .thenReturn(friendPromo(code = "MARCH20", type = PromoCodeType.MARKETING, owner = referrer))

        assertCode(ErrorCode.REFERRAL_CODE_INVALID) { service.claim(invitee, "MARCH20") }
    }

    @Test
    fun `claim rejects a disabled referral code`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        whenever(promoCodeRepository.findByCode("FRIEND7X"))
            .thenReturn(friendPromo(status = PromoCodeStatus.DISABLED))

        assertCode(ErrorCode.REFERRAL_CODE_INVALID) { service.claim(invitee, "FRIEND7X") }
    }

    @Test
    fun `claim persists an ATTRIBUTED referral and audits it`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        whenever(promoCodeRepository.findByCode("FRIEND7X")).thenReturn(friendPromo())
        whenever(referralRepository.saveAndFlush(any<Referral>())).thenAnswer { it.arguments[0] }
        whenever(paymentsFeatureFlag.isEnabled).thenReturn(false)

        val result = service.claim(invitee, "friend7x") // lower-case normalises

        assertEquals(ReferralStatus.ATTRIBUTED, result.status)
        // Honesty requirement: rewards/discounts cannot be spent while payments are off.
        assertFalse(result.spendable)
        verify(referralRepository).saveAndFlush(
            argThat<Referral> {
                referrer.id == referrerId && invitee.id == inviteeId && status == ReferralStatus.ATTRIBUTED
            },
        )
        verify(auditService).log(
            eq("REFERRAL_ATTRIBUTED"), eq(inviteeId),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `claim race - unique violation surfaces as a domain error, never a 500`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED)).thenReturn(0L)
        whenever(promoCodeRepository.findByCode("FRIEND7X")).thenReturn(friendPromo())
        // The loser of the race hits uq_referrals_invitee.
        whenever(referralRepository.saveAndFlush(any<Referral>()))
            .thenThrow(DataIntegrityViolationException("uq_referrals_invitee"))

        assertCode(ErrorCode.REFERRAL_ALREADY_CLAIMED) { service.claim(invitee, "FRIEND7X") }
    }

    // --- myReferral ---

    @Test
    fun `myReferral mints a personal code lazily on first call`() {
        whenever(
            promoCodeRepository.findFirstByOwnerIdAndTypeAndStatus(
                referrerId, PromoCodeType.REFERRAL_FRIEND, PromoCodeStatus.ACTIVE,
            ),
        ).thenReturn(null)
        whenever(promoCodeRepository.findByCode(any())).thenReturn(null)
        whenever(promoCodeRepository.saveAndFlush(any<PromoCode>())).thenAnswer { it.arguments[0] }
        whenever(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(referrerId)).thenReturn(emptyList())
        whenever(paymentsFeatureFlag.isEnabled).thenReturn(false)

        val dto = service.myReferral(referrer)

        verify(promoCodeRepository).saveAndFlush(
            argThat<PromoCode> { type == PromoCodeType.REFERRAL_FRIEND && owner?.id == referrerId },
        )
        assertTrue(dto.code.matches(Regex("^[A-Z0-9_-]{3,32}$")), "code must satisfy the promo_codes CHECK: ${dto.code}")
        assertEquals("https://qleex.com/?ref=${dto.code}", dto.shareUrl)
        assertEquals(0, dto.invitedCount)
        assertFalse(dto.rewardsSpendable)
    }

    @Test
    fun `myReferral reuses the existing personal code and counts referrals`() {
        whenever(
            promoCodeRepository.findFirstByOwnerIdAndTypeAndStatus(
                referrerId, PromoCodeType.REFERRAL_FRIEND, PromoCodeStatus.ACTIVE,
            ),
        ).thenReturn(friendPromo())
        whenever(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(referrerId)).thenReturn(
            listOf(
                attributedReferral(ReferralStatus.ATTRIBUTED),
                attributedReferral(ReferralStatus.QUALIFIED),
                attributedReferral(ReferralStatus.REWARDED),
            ),
        )
        whenever(paymentsFeatureFlag.isEnabled).thenReturn(true)

        val dto = service.myReferral(referrer)

        assertEquals("FRIEND7X", dto.code)
        assertEquals(3, dto.invitedCount)
        assertEquals(2, dto.qualifiedCount) // QUALIFIED + REWARDED
        assertEquals(1, dto.rewardedCount)
        assertTrue(dto.rewardsSpendable)
        verify(promoCodeRepository, never()).save(any<PromoCode>())
    }

    // --- anti-abuse: the referrer side ---
    //
    // Attribution is already guarded (self-claim, one-invitee-forever, claim window, zero
    // completed bookings). The REFERRER side was not: without a cap, minting N throwaway
    // accounts and putting one cheap completed booking through each harvests N rewards.
    // Every serious referral programme caps the payout side; these pin that.

    private fun serviceWith(props: ReferralProperties) {
        service = ReferralService(
            referralRepository, promoCodeRepository, bookingRepository,
            paymentsFeatureFlag, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(),
            AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            props,
            fixedClock,
        )
    }

    private fun arrangeQualifyingBooking(referral: Referral) {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking()))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(referral)
        lenient().whenever(promoCodeRepository.findByCode(any())).thenReturn(null)
        lenient().whenever(promoCodeRepository.save(any<PromoCode>())).thenAnswer { it.arguments[0] }
        whenever(referralRepository.save(any<Referral>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `rejects the referral instead of minting when the referrer hit the lifetime cap`() {
        serviceWith(ReferralProperties(enabled = true, maxRewardsPerReferrer = 2))
        val referral = attributedReferral()
        arrangeQualifyingBooking(referral)
        whenever(referralRepository.countRewardedByReferrer(referrerId)).thenReturn(2L)

        service.onBookingCompleted(bookingId)

        // No reward code exists, and the referral is parked in a terminal state so the
        // same invitee cannot be re-processed forever.
        verify(promoCodeRepository, never()).save(any<PromoCode>())
        assertEquals(ReferralStatus.REJECTED, referral.status)
        assertNull(referral.rewardPromoCode)
    }

    @Test
    fun `rejects the referral when the referrer hit the rolling-window cap`() {
        serviceWith(
            ReferralProperties(enabled = true, maxRewardsPerWindow = 3, rewardWindowDays = 30),
        )
        val referral = attributedReferral()
        arrangeQualifyingBooking(referral)
        whenever(referralRepository.countRewardedByReferrer(referrerId)).thenReturn(3L)
        whenever(referralRepository.countRewardedByReferrerSince(eq(referrerId), any())).thenReturn(3L)

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
        assertEquals(ReferralStatus.REJECTED, referral.status)
    }

    @Test
    fun `does not pay a referrer whose account is no longer active`() {
        val banned = testUser(id = referrerId, role = Role.CLIENT, createdAt = Instant.parse("2025-01-01T00:00:00Z"))
        banned.status = UserStatus.BANNED
        val referral = Referral(
            referrer = banned,
            invitee = invitee,
            invitePromoCode = friendPromo(),
            status = ReferralStatus.ATTRIBUTED,
            attributedAt = Instant.parse("2025-06-01T11:30:00Z"),
        )
        setId(referral, referralId)
        arrangeQualifyingBooking(referral)

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
        assertEquals(ReferralStatus.REJECTED, referral.status)
    }

    // A reward used to be earned by ANY completed booking, at any price. With settlement
    // happening off-platform, "completed" costs an attacker nothing to manufacture — a
    // 1 ₽ service marked done mints a percentage discount. The qualifying booking must
    // therefore clear a floor of its own.
    @Test
    fun `a token-priced qualifying booking does not earn a reward`() {
        val referral = attributedReferral()
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(testBooking(priceKopecks = 100)))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(referral)
        whenever(referralRepository.save(any<Referral>())).thenAnswer { it.arguments[0] }

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
        assertEquals(ReferralStatus.REJECTED, referral.status)
    }

    @Test
    fun `a booking at exactly the qualifying floor does earn a reward`() {
        val props = ReferralProperties(enabled = true)
        serviceWith(props)
        val referral = attributedReferral()
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(testBooking(priceKopecks = props.minQualifyingOrderKopecks)))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(referral)
        whenever(promoCodeRepository.findByCode(any())).thenReturn(null)
        whenever(promoCodeRepository.save(any<PromoCode>())).thenAnswer { it.arguments[0] }
        whenever(referralRepository.save(any<Referral>())).thenAnswer { it.arguments[0] }

        service.onBookingCompleted(bookingId)

        assertEquals(ReferralStatus.REWARDED, referral.status)
    }

    // A percentage discount with no ceiling is an open cheque on an expensive service.
    @Test
    fun `the minted reward carries a money ceiling by default`() {
        val referral = attributedReferral()
        arrangeQualifyingBooking(referral)
        val captor = argumentCaptor<PromoCode>()

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository).save(captor.capture())
        assertNotNull(captor.firstValue.discountCapKopecks, "награда без потолка = открытый чек")
    }

    // Attribution must be CAUSAL: a code applied after the visit was already booked did
    // not cause that visit, so it must not credit the referrer.
    @Test
    fun `claim is refused when the invitee already has a live booking`() {
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)
        whenever(bookingRepository.countByClientIdAndStatusNot(inviteeId, BookingStatus.CANCELLED))
            .thenReturn(1L)

        assertCode(ErrorCode.REFERRAL_NOT_ELIGIBLE) { service.claim(invitee, "FRIEND10") }
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `still mints while the referrer is under both caps`() {
        serviceWith(
            ReferralProperties(enabled = true, maxRewardsPerReferrer = 25, maxRewardsPerWindow = 5),
        )
        val referral = attributedReferral()
        arrangeQualifyingBooking(referral)
        whenever(referralRepository.countRewardedByReferrer(referrerId)).thenReturn(4L)
        whenever(referralRepository.countRewardedByReferrerSince(eq(referrerId), any())).thenReturn(4L)

        service.onBookingCompleted(bookingId)

        assertEquals(ReferralStatus.REWARDED, referral.status)
        verify(promoCodeRepository).save(any<PromoCode>())
    }

    // --- reward on first COMPLETED booking ---

    @Test
    fun `first completed booking qualifies the referral and mints the reward`() {
        val referral = attributedReferral()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking()))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(referral)
        whenever(promoCodeRepository.findByCode(any())).thenReturn(null)
        whenever(promoCodeRepository.save(any<PromoCode>())).thenAnswer { it.arguments[0] }
        whenever(referralRepository.save(any<Referral>())).thenAnswer { it.arguments[0] }

        service.onBookingCompleted(bookingId)

        assertEquals(ReferralStatus.REWARDED, referral.status)
        assertEquals(fixedInstant, referral.qualifiedAt)
        assertEquals(fixedInstant, referral.rewardedAt)
        assertEquals(bookingId, referral.qualifyingBooking?.id)
        assertNotNull(referral.rewardPromoCode)
        verify(promoCodeRepository).save(
            argThat<PromoCode> { type == PromoCodeType.REFERRAL_REWARD && owner?.id == referrerId },
        )
        verify(auditService).log(
            eq("REFERRAL_QUALIFIED"), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
        verify(auditService).log(
            eq("REFERRAL_REWARDED"), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `second completed booking does not mint a second reward`() {
        val referral = attributedReferral(ReferralStatus.REWARDED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking()))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(referral)

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
        verify(referralRepository, never()).save(any())
        verify(auditService, never()).log(
            eq("REFERRAL_REWARDED"), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `a cancelled or no-show booking never mints a reward`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking(BookingStatus.NO_SHOW)))

        service.onBookingCompleted(bookingId)

        verify(referralRepository, never()).findByInviteeId(any())
        verify(promoCodeRepository, never()).save(any<PromoCode>())
    }

    @Test
    fun `completed booking by a non-referred client is a no-op`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking()))
        whenever(referralRepository.findByInviteeId(inviteeId)).thenReturn(null)

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
    }

    @Test
    fun `reward is not minted while the feature is disabled`() {
        disable()
        lenient().whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(testBooking()))

        service.onBookingCompleted(bookingId)

        verify(promoCodeRepository, never()).save(any<PromoCode>())
        verify(referralRepository, never()).save(any())
    }

    @Test
    fun `unknown booking id is a no-op`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        service.onBookingCompleted(bookingId)

        verify(referralRepository, never()).save(any())
    }
}
