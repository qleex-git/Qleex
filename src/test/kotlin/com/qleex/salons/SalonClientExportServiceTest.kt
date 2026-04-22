package com.qleex.salons

import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.ClientExportRow
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.subscriptions.SubscriptionService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.*

@ExtendWith(MockitoExtension::class)
class SalonClientExportServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var clientCrmAssembler: ClientCrmAssembler

    @Mock lateinit var subscriptionService: SubscriptionService

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    private lateinit var service: SalonClientExportService

    private val ownerUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val ownerProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val salonMasterId1 = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val salonMasterId2 = UUID.fromString("00000000-0000-0000-0000-000000000202")
    private val clientId1 = UUID.fromString("00000000-0000-0000-0000-000000000301")

    private val ownerUser = testUser(id = ownerUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testSalon(): Salon {
        val salon = Salon(owner = ownerUser, name = "Test Salon", city = "Moscow")
        setId(salon, salonId)
        return salon
    }

    private fun testOwnerProfile(): MasterProfile {
        val profile = MasterProfile(user = ownerUser, displayName = "Owner", city = "Moscow")
        setId(profile, ownerProfileId)
        return profile
    }

    private fun testSalonMaster(id: UUID, salon: Salon): SalonMaster {
        val sm = SalonMaster(salon = salon, displayName = "Мастер")
        setId(sm, id)
        return sm
    }

    @BeforeEach
    fun setUp() {
        service = SalonClientExportService(
            salonRepository, salonMasterRepository, masterProfileRepository,
            clientCrmAssembler, subscriptionService, userAuthIdentityRepository, redisTemplate,
        )
    }

    @Test
    fun `export assembles across all active salon masters`() {
        val salon = testSalon()
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(testOwnerProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(testSalonMaster(salonMasterId1, salon), testSalonMaster(salonMasterId2, salon)))
        whenever(subscriptionService.isPremiumMaster(ownerProfileId)).thenReturn(false)
        whenever(
            clientCrmAssembler.exportClientListForSalon(
                ownerProfileId,
                listOf(salonMasterId1, salonMasterId2),
                SalonClientExportService.MAX_ROWS_FREE,
            )
        ).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "Анна", tags = listOf("VIP"),
                    segment = ClientSegment.LOYAL, totalVisits = 7,
                    lastVisitAt = Instant.parse("2025-06-01T10:00:00Z"), birthday = LocalDate.of(1992, 5, 10),
                    internalRating = 5, note = "Регулярный клиент",
                )
            )
        )
        whenever(userAuthIdentityRepository.findAllByUserIdIn(listOf(clientId1))).thenReturn(emptyList())

        val csv = String(service.export(ownerUser), Charsets.UTF_8)

        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка"))
        assertTrue(csv.contains("Анна"))
        assertTrue(csv.contains("VIP"))
        assertTrue(csv.contains("LOYAL"))
        assertTrue(csv.contains("01.06.2025"))
        assertTrue(csv.contains("10.05.1992"))
        assertTrue(csv.contains("Регулярный клиент"))
    }

    @Test
    fun `export throws NotFound when salon missing`() {
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(null)

        assertThrows<NotFoundException> { service.export(ownerUser) }
    }

    @Test
    fun `export throws NotFound when owner profile missing`() {
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(testSalon())
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(null)

        assertThrows<NotFoundException> { service.export(ownerUser) }
    }

    @Test
    fun `export rate-limits via Redis (second call in window throws)`() {
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(testSalon())
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(testOwnerProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(false)

        assertThrows<BusinessRuleException> { service.export(ownerUser) }
    }

    @Test
    fun `export uses premium cap for premium salons`() {
        val salon = testSalon()
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(testOwnerProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(testSalonMaster(salonMasterId1, salon)))
        whenever(subscriptionService.isPremiumMaster(ownerProfileId)).thenReturn(true)
        whenever(
            clientCrmAssembler.exportClientListForSalon(
                ownerProfileId, listOf(salonMasterId1), SalonClientExportService.MAX_ROWS_PREMIUM,
            )
        ).thenReturn(emptyList())

        service.export(ownerUser)

        verify(clientCrmAssembler).exportClientListForSalon(
            ownerProfileId, listOf(salonMasterId1), SalonClientExportService.MAX_ROWS_PREMIUM,
        )
    }

    @Test
    fun `export handles salon with no active masters`() {
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(testSalon())
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(testOwnerProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(emptyList())
        whenever(subscriptionService.isPremiumMaster(ownerProfileId)).thenReturn(false)
        whenever(
            clientCrmAssembler.exportClientListForSalon(
                ownerProfileId, emptyList(), SalonClientExportService.MAX_ROWS_FREE,
            )
        ).thenReturn(emptyList())

        val csv = String(service.export(ownerUser), Charsets.UTF_8)

        // Header row only — no client data.
        val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(1, lines.size)
    }
}
