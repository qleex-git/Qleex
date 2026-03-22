package com.qleex.bookings

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingFundingResolverTest {

    @Mock lateinit var giftCardRepository: GiftCardRepository
    @Mock lateinit var clientPackageRepository: ClientPackageRepository

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private lateinit var resolver: BookingFundingResolver

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val otherMasterId = UUID.fromString("00000000-0000-0000-0000-000000000030")
    private val otherServiceId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val giftCardId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val clientPackageId = UUID.fromString("00000000-0000-0000-0000-000000000060")
    private val otherUserId = UUID.fromString("00000000-0000-0000-0000-000000000070")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val otherUser = testUser(id = otherUserId, role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(id: UUID = masterId): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(profile, id)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200_000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testGiftCard(
        balance: Int = 200_000,
        status: GiftCardStatus = GiftCardStatus.ACTIVE,
        expiresAt: Instant = fixedInstant.plusSeconds(86400),
        master: MasterProfile? = null,
        redeemedBy: com.qleex.users.entity.User? = null,
    ): GiftCard {
        val card = GiftCard(
            code = "QLEEX-TEST-CODE",
            purchaser = otherUser,
            amountKopecks = 200_000,
            balanceKopecks = balance,
            status = status,
            master = master,
            expiresAt = expiresAt,
        )
        card.redeemedBy = redeemedBy
        setId(card, giftCardId)
        return card
    }

    private fun testClientPackage(
        status: ClientPackageStatus = ClientPackageStatus.ACTIVE,
        expiresAt: Instant = fixedInstant.plusSeconds(86400 * 30),
        sessionsRemaining: Int = 5,
        masterProfileId: UUID = masterId,
        serviceEntityId: UUID = serviceId,
    ): ClientPackage {
        val master = testMasterProfile(masterProfileId)
        val service = testMasterService(master)
        setId(service, serviceEntityId)
        val pkgDef = ServicePackage(
            master = master, service = service, name = "5 sessions",
            sessionsTotal = 5, priceKopecks = 800_000, validDays = 90,
        )
        val cp = ClientPackage(
            client = clientUser,
            packageDef = pkgDef,
            master = master,
            service = service,
            sessionsTotal = 5,
            sessionsRemaining = sessionsRemaining,
            priceKopecks = 800_000,
            expiresAt = expiresAt,
            status = status,
        )
        setId(cp, clientPackageId)
        return cp
    }

    @BeforeEach
    fun setUp() {
        resolver = BookingFundingResolver(giftCardRepository, clientPackageRepository, fixedClock)
    }

    @Test
    fun `standardPayment when no funding source provided`() {
        val result = resolver.resolve(
            effectivePriceKopecks = 200_000,
            giftCardCode = null,
            clientPackageId = null,
            user = clientUser,
            masterId = masterId,
            serviceId = serviceId,
        )
        assertTrue(result is BookingFunding.StandardPayment)
        assertEquals(200_000, (result as BookingFunding.StandardPayment).amountKopecks)
    }

    @Test
    fun `giftCardOnly when card fully covers price`() {
        val card = testGiftCard(balance = 200_000)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        val result = resolver.resolve(
            effectivePriceKopecks = 200_000,
            giftCardCode = "QLEEX-TEST-CODE",
            clientPackageId = null,
            user = clientUser,
            masterId = masterId,
            serviceId = serviceId,
        )
        assertTrue(result is BookingFunding.GiftCardOnly)
        val gc = result as BookingFunding.GiftCardOnly
        assertEquals(200_000, gc.amountKopecks)
        assertSame(card, gc.giftCard)
    }

    @Test
    fun `giftCardPlusCard when card partially covers price`() {
        val card = testGiftCard(balance = 120_000)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        val result = resolver.resolve(
            effectivePriceKopecks = 200_000,
            giftCardCode = "QLEEX-TEST-CODE",
            clientPackageId = null,
            user = clientUser,
            masterId = masterId,
            serviceId = serviceId,
        )
        assertTrue(result is BookingFunding.GiftCardPlusCard)
        val gc = result as BookingFunding.GiftCardPlusCard
        assertEquals(120_000, gc.giftCardAmountKopecks)
        assertEquals(80_000, gc.remainderKopecks)
    }

    @Test
    fun `packageSession with valid package`() {
        val cp = testClientPackage()
        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        val result = resolver.resolve(
            effectivePriceKopecks = 200_000,
            giftCardCode = null,
            clientPackageId = clientPackageId,
            user = clientUser,
            masterId = masterId,
            serviceId = serviceId,
        )
        assertTrue(result is BookingFunding.PackageSession)
        assertSame(cp, (result as BookingFunding.PackageSession).clientPackage)
    }

    @Test
    fun `package plus promo rejected`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = null,
                clientPackageId = clientPackageId,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
                hasPromo = true,
            )
        }
        assertTrue(ex.message!!.contains("промокод", ignoreCase = true))
    }

    @Test
    fun `package plus giftCard rejected`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = "QLEEX-TEST-CODE",
                clientPackageId = clientPackageId,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
        assertTrue(ex.message!!.contains("сертификат", ignoreCase = true))
    }

    @Test
    fun `giftCard expired rejected`() {
        val card = testGiftCard(expiresAt = fixedInstant.minusSeconds(3600))
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = "QLEEX-TEST-CODE",
                clientPackageId = null,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
    }

    @Test
    fun `giftCard fully used rejected`() {
        val card = testGiftCard(balance = 200_000, status = GiftCardStatus.FULLY_USED)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = "QLEEX-TEST-CODE",
                clientPackageId = null,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
    }

    @Test
    fun `giftCard master restricted wrong master rejected`() {
        val restrictedMaster = testMasterProfile(otherMasterId)
        val card = testGiftCard(master = restrictedMaster)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = "QLEEX-TEST-CODE",
                clientPackageId = null,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
        assertTrue(ex.message!!.contains("мастера", ignoreCase = true))
    }

    @Test
    fun `giftCard auto-links unredeemed user`() {
        val card = testGiftCard(redeemedBy = null)
        whenever(giftCardRepository.findByCodeForUpdate("QLEEX-TEST-CODE")).thenReturn(card)

        resolver.resolve(
            effectivePriceKopecks = 200_000,
            giftCardCode = "QLEEX-TEST-CODE",
            clientPackageId = null,
            user = clientUser,
            masterId = masterId,
            serviceId = serviceId,
        )

        assertSame(clientUser, card.redeemedBy)
        assertNotNull(card.redeemedAt)
    }

    @Test
    fun `package expired rejected`() {
        val cp = testClientPackage(expiresAt = fixedInstant.minusSeconds(3600))
        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = null,
                clientPackageId = clientPackageId,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
    }

    @Test
    fun `package wrong service rejected`() {
        val cp = testClientPackage(serviceEntityId = otherServiceId)
        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(
                effectivePriceKopecks = 200_000,
                giftCardCode = null,
                clientPackageId = clientPackageId,
                user = clientUser,
                masterId = masterId,
                serviceId = serviceId,
            )
        }
        assertTrue(ex.message!!.contains("не подходит", ignoreCase = true))
    }
}
