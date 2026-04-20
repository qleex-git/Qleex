package com.qleex.giftcards

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.giftcards.dto.PurchaseGiftCardDto
import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import com.qleex.giftcards.repository.GiftCardUsageRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.*

@ExtendWith(MockitoExtension::class)
class GiftCardServiceTest {

    @Mock lateinit var giftCardRepository: GiftCardRepository

    @Mock lateinit var giftCardUsageRepository: GiftCardUsageRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    private lateinit var service: GiftCardService

    private val fixedNow = Instant.parse("2026-03-22T12:00:00Z")
    private val clock = Clock.fixed(fixedNow, ZoneId.of("UTC"))

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val otherUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val giftCardId = UUID.fromString("00000000-0000-0000-0000-000000000100")

    private val clientUser = testUser(id = userId, role = Role.CLIENT)
    private val otherUser = testUser(id = otherUserId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Test Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testGiftCard(
        code: String = "QLEEX-ABCD-EFGH",
        amountKopecks: Long = 300000L,
        balanceKopecks: Long = 300000L,
        status: GiftCardStatus = GiftCardStatus.ACTIVE,
        expiresAt: Instant = fixedNow.plus(Duration.ofDays(365)),
        master: MasterProfile? = null,
        redeemedBy: com.qleex.users.entity.User? = null,
    ): GiftCard {
        val card = GiftCard(
            code = code,
            purchaser = clientUser,
            amountKopecks = amountKopecks,
            balanceKopecks = balanceKopecks,
            status = status,
            expiresAt = expiresAt,
            master = master,
            purchasedAt = fixedNow,
            activatedAt = fixedNow,
            redeemedBy = redeemedBy,
            redeemedAt = if (redeemedBy != null) fixedNow else null,
        )
        setId(card, giftCardId)
        return card
    }

    @BeforeEach
    fun setUp() {
        service = GiftCardService(giftCardRepository, giftCardUsageRepository, masterProfileRepository, clock)
    }

    // 1. purchase creates ACTIVE card with correct amount
    @Test
    fun `purchase creates ACTIVE card with correct amount`() {
        val dto = PurchaseGiftCardDto(amount = 3000, recipientName = "Alice", message = "Happy Birthday!")
        whenever(giftCardRepository.findByCode(any())).thenReturn(null)
        whenever(giftCardRepository.save(any<GiftCard>())).thenAnswer { invocation ->
            val card = invocation.getArgument<GiftCard>(0)
            setId(card, giftCardId)
            card
        }

        val result = service.purchase(clientUser, dto)

        assertEquals(3000, result.amount)
        assertEquals(3000, result.balance)
        assertEquals(GiftCardStatus.ACTIVE, result.status)
        assertEquals("Alice", result.recipientName)
        assertEquals("Happy Birthday!", result.message)
        assertNotNull(result.purchasedAt)
        assertFalse(result.isRedeemed)
    }

    // 2. purchase generates QLEEX-XXXX-XXXX code
    @Test
    fun `purchase generates code in QLEEX-XXXX-XXXX format`() {
        val dto = PurchaseGiftCardDto(amount = 1000)
        whenever(giftCardRepository.findByCode(any())).thenReturn(null)
        whenever(giftCardRepository.save(any<GiftCard>())).thenAnswer { invocation ->
            val card = invocation.getArgument<GiftCard>(0)
            setId(card, giftCardId)
            card
        }

        val result = service.purchase(clientUser, dto)

        assertTrue(result.code.matches(Regex("^QLEEX-[A-Z2-9]{4}-[A-Z2-9]{4}$")))
    }

    // 3. check returns balance for valid code
    @Test
    fun `check returns balance for valid code`() {
        val card = testGiftCard(balanceKopecks = 200000)
        whenever(giftCardRepository.findByCode("QLEEX-ABCD-EFGH")).thenReturn(card)

        val result = service.check("QLEEX-ABCD-EFGH")

        assertEquals(2000, result.balance)
        assertEquals(GiftCardStatus.ACTIVE, result.status)
        assertFalse(result.isRedeemed)
    }

    // 4. check throws for invalid code
    @Test
    fun `check throws for invalid code`() {
        whenever(giftCardRepository.findByCode("QLEEX-XXXX-YYYY")).thenReturn(null)

        assertThrows<NotFoundException> {
            service.check("QLEEX-XXXX-YYYY")
        }
    }

    // 5. redeem links card to user
    @Test
    fun `redeem links card to user`() {
        val card = testGiftCard()
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-ABCD-EFGH")).thenReturn(card)
        whenever(giftCardRepository.save(any<GiftCard>())).thenAnswer { it.getArgument<GiftCard>(0) }

        val result = service.redeem(clientUser, "QLEEX-ABCD-EFGH")

        assertTrue(result.isRedeemed)
        assertEquals(clientUser, card.redeemedBy)
        assertNotNull(card.redeemedAt)
    }

    // 6. redeem idempotent for same user
    @Test
    fun `redeem idempotent for same user`() {
        val card = testGiftCard(redeemedBy = clientUser)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-ABCD-EFGH")).thenReturn(card)

        val result = service.redeem(clientUser, "QLEEX-ABCD-EFGH")

        assertTrue(result.isRedeemed)
        verify(giftCardRepository, never()).save(any())
    }

    // 7. redeem rejects another user
    @Test
    fun `redeem rejects card already linked to another user`() {
        val card = testGiftCard(redeemedBy = otherUser)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-ABCD-EFGH")).thenReturn(card)

        assertThrows<BusinessRuleException> {
            service.redeem(clientUser, "QLEEX-ABCD-EFGH")
        }
    }

    // 8. redeem rejects expired card
    @Test
    fun `redeem rejects expired card`() {
        val card = testGiftCard(expiresAt = fixedNow.minus(Duration.ofDays(1)))
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-ABCD-EFGH")).thenReturn(card)

        assertThrows<BusinessRuleException> {
            service.redeem(clientUser, "QLEEX-ABCD-EFGH")
        }
    }

    // 9. reserveBalance deducts correctly
    @Test
    fun `reserveBalance deducts full amount when balance sufficient`() {
        val card = testGiftCard(balanceKopecks = 300000)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        val deducted = service.reserveBalance(giftCardId, 150000, masterId)

        assertEquals(150000, deducted)
        assertEquals(150000, card.balanceKopecks)
    }

    // 10. reserveBalance returns min(balance, max)
    @Test
    fun `reserveBalance returns min of balance and requested amount`() {
        val card = testGiftCard(balanceKopecks = 100000)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        val deducted = service.reserveBalance(giftCardId, 300000, masterId)

        assertEquals(100000, deducted)
        assertEquals(0, card.balanceKopecks)
    }

    // 11. reserveBalance rejects expired
    @Test
    fun `reserveBalance rejects expired card`() {
        val card = testGiftCard(expiresAt = fixedNow.minus(Duration.ofDays(1)))
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        assertThrows<BusinessRuleException> {
            service.reserveBalance(giftCardId, 100000, masterId)
        }
    }

    // 12. reserveBalance rejects master-restricted card for wrong master
    @Test
    fun `reserveBalance rejects master-restricted card for wrong master`() {
        val master = testMasterProfile()
        val card = testGiftCard(master = master)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        val wrongMasterId = UUID.fromString("00000000-0000-0000-0000-000000000099")

        assertThrows<BusinessRuleException> {
            service.reserveBalance(giftCardId, 100000, wrongMasterId)
        }
    }

    // 13. restoreBalance adds back amount
    @Test
    fun `restoreBalance adds back amount`() {
        val card = testGiftCard(balanceKopecks = 100000, status = GiftCardStatus.PARTIALLY_USED)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        service.restoreBalance(giftCardId, 50000)

        assertEquals(150000, card.balanceKopecks)
        assertEquals(GiftCardStatus.PARTIALLY_USED, card.status)
    }

    // 14. restoreBalance caps at amountKopecks
    @Test
    fun `restoreBalance caps at amountKopecks`() {
        val card = testGiftCard(amountKopecks = 300000, balanceKopecks = 250000, status = GiftCardStatus.PARTIALLY_USED)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        service.restoreBalance(giftCardId, 200000)

        assertEquals(300000, card.balanceKopecks)
        assertEquals(GiftCardStatus.ACTIVE, card.status)
    }

    // 15. status transitions: ACTIVE -> PARTIALLY_USED -> FULLY_USED
    @Test
    fun `reserveBalance transitions ACTIVE to PARTIALLY_USED then FULLY_USED`() {
        val card = testGiftCard(balanceKopecks = 300000)
        whenever(giftCardRepository.findByIdForUpdate(giftCardId)).thenReturn(card)

        // Partial use
        service.reserveBalance(giftCardId, 100000, masterId)
        assertEquals(GiftCardStatus.PARTIALLY_USED, card.status)
        assertEquals(200000, card.balanceKopecks)

        // Full use
        service.reserveBalance(giftCardId, 200000, masterId)
        assertEquals(GiftCardStatus.FULLY_USED, card.status)
        assertEquals(0, card.balanceKopecks)
    }

    // 16. normalizeCode handles various formats
    @Test
    fun `normalizeCode handles format without dashes`() {
        assertEquals("QLEEX-ABCD-EFGH", service.normalizeCode("QLEEXABCDEFGH"))
        assertEquals("QLEEX-ABCD-EFGH", service.normalizeCode("  qleex-abcd-efgh  "))
        assertEquals("QLEEX-ABCD-EFGH", service.normalizeCode("QLEEX ABCD EFGH"))
    }
}
