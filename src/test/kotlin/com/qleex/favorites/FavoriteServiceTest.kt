package com.qleex.favorites

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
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

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var outboxService: OutboxService

    private lateinit var favoriteService: FavoriteService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val clientUser = testUser(id = userId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 12345L)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(favoritesCount: Int = 0): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        profile.favoritesCount = favoritesCount
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        favoriteService = FavoriteService(
            favoriteRepository, masterProfileRepository, masterServiceRepository,
            masterPortfolioPhotoRepository, bookingRepository, auditService, outboxService,
        )
    }

    @Test
    fun `addFavorite saves favorite, increments counter, and audits`() {
        val profile = testMasterProfile(favoritesCount = 5)
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(0)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(favoriteRepository.save(any<Favorite>())).thenAnswer { it.arguments[0] }
        whenever(masterProfileRepository.incrementFavoritesCount(masterId)).thenReturn(1)

        favoriteService.addFavorite(clientUser, masterId)

        verify(favoriteRepository).save(any<Favorite>())
        verify(masterProfileRepository).incrementFavoritesCount(masterId)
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
    fun `addFavorite is idempotent when already exists — no counter change`() {
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(true)

        favoriteService.addFavorite(clientUser, masterId)

        verify(favoriteRepository, never()).save(any<Favorite>())
        verify(masterProfileRepository, never()).incrementFavoritesCount(any())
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
    fun `removeFavorite decrements counter when row deleted`() {
        whenever(favoriteRepository.deleteByUserIdAndMasterId(userId, masterId)).thenReturn(1L)
        whenever(masterProfileRepository.decrementFavoritesCount(masterId)).thenReturn(1)

        favoriteService.removeFavorite(clientUser, masterId)

        verify(masterProfileRepository).decrementFavoritesCount(masterId)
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
    fun `removeFavorite does not decrement when nothing deleted`() {
        whenever(favoriteRepository.deleteByUserIdAndMasterId(userId, masterId)).thenReturn(0L)

        favoriteService.removeFavorite(clientUser, masterId)

        verify(masterProfileRepository, never()).decrementFavoritesCount(any())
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

    // ── Milestone tests ──────────────────────────────────────────

    @Test
    fun `addFavorite publishes milestone when crossing threshold 9 to 10`() {
        val profile = testMasterProfile(favoritesCount = 9)
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(0)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(favoriteRepository.save(any<Favorite>())).thenAnswer { it.arguments[0] }
        whenever(masterProfileRepository.incrementFavoritesCount(masterId)).thenReturn(1)

        favoriteService.addFavorite(clientUser, masterId)

        verify(outboxService).publish(argThat<DomainEvent.FavoriteMilestone> {
            this.data.milestone == 10 && this.data.masterId == masterId
        })
    }

    @Test
    fun `addFavorite does not publish milestone when not crossing threshold 10 to 11`() {
        val profile = testMasterProfile(favoritesCount = 10)
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(false)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(0)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(favoriteRepository.save(any<Favorite>())).thenAnswer { it.arguments[0] }
        whenever(masterProfileRepository.incrementFavoritesCount(masterId)).thenReturn(1)

        favoriteService.addFavorite(clientUser, masterId)

        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `addFavorite idempotent does not publish milestone`() {
        whenever(favoriteRepository.existsByUserIdAndMasterId(userId, masterId)).thenReturn(true)

        favoriteService.addFavorite(clientUser, masterId)

        verify(outboxService, never()).publish(any())
    }
}
