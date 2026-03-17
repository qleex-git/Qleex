package com.qleex.favorites

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class FavoriteServiceTest {

    @Mock lateinit var favoriteRepository: FavoriteRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var auditService: AuditService

    private lateinit var favoriteService: FavoriteService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val clientUser = testUser(id = userId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        favoriteService = FavoriteService(
            favoriteRepository, masterProfileRepository, masterServiceRepository, bookingRepository, auditService,
        )
    }

    @Test
    fun `addFavorite saves favorite and audits`() {
        val profile = testMasterProfile()
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(0)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(favoriteRepository.save(any<Favorite>())).thenAnswer { it.arguments[0] }

        favoriteService.addFavorite(clientUser, masterId)

        verify(favoriteRepository).save(any<Favorite>())
        verify(auditService).log(
            action = eq("FAVORITE_ADDED"),
            actorId = eq(userId),
            entityType = eq("MASTER_PROFILE"),
            entityId = eq(masterId.toString()),
            metadata = isNull(),
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `addFavorite is idempotent when already exists`() {
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(true)

        favoriteService.addFavorite(clientUser, masterId)

        verify(favoriteRepository, never()).save(any<Favorite>())
    }

    @Test
    fun `addFavorite throws when max reached`() {
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(100)

        assertThrows(BusinessRuleException::class.java) {
            favoriteService.addFavorite(clientUser, masterId)
        }
    }

    @Test
    fun `addFavorite throws when master not found`() {
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(0)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            favoriteService.addFavorite(clientUser, masterId)
        }
    }

    @Test
    fun `removeFavorite deletes and audits`() {
        favoriteService.removeFavorite(clientUser, masterId)

        verify(favoriteRepository).deleteByUserIdAndMasterId(userId, masterId)
        verify(auditService).log(
            action = eq("FAVORITE_REMOVED"),
            actorId = eq(userId),
            entityType = eq("MASTER_PROFILE"),
            entityId = eq(masterId.toString()),
            metadata = isNull(),
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `getFavoriteIds delegates to repository`() {
        val ids = setOf(masterId)
        whenever(favoriteRepository.findMasterIdsByUserId(userId)).thenReturn(ids)

        val result = favoriteService.getFavoriteIds(userId)

        assertEquals(ids, result)
    }

    @Test
    fun `getFavoriteMasters returns empty list when no favorites`() {
        whenever(favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)).thenReturn(emptyList())

        val result = favoriteService.getFavoriteMasters(clientUser)

        assertTrue(result.isEmpty())
    }

    @Test
    fun `getFavoriteMasters returns summary DTOs with services`() {
        val profile = testMasterProfile()
        val favorite = Favorite(user = clientUser, master = profile)
        setId(favorite, UUID.randomUUID())

        val service = MasterService(master = profile, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.randomUUID())

        whenever(favoriteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)).thenReturn(listOf(favorite))
        whenever(masterProfileRepository.findAllById(listOf(masterId))).thenReturn(listOf(profile))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(listOf(service))

        val result = favoriteService.getFavoriteMasters(clientUser)

        assertEquals(1, result.size)
        assertEquals("Master", result[0].displayName)
        assertEquals(1, result[0].services.size)
    }
}
