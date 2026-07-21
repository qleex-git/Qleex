package com.qleex.favorites

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.favorites.dto.BulkFavoriteRejectionReason
import com.qleex.favorites.entity.Favorite
import com.qleex.masters.MasterCatalogProperties
import com.qleex.masters.MasterVisibilityPolicy
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * The bulk-add endpoint exists for exactly one reason: the guest → account
 * favourites merge used to fire N sequential POSTs, each of which took its own
 * write transaction, evicted the whole `masters-list` + `master-profile` caches
 * and could fan out a milestone notification.
 *
 * These tests pin the properties that make the single call a correct
 * replacement for that loop: idempotence, per-id verdicts (no wholesale
 * failure), a server-enforced cap that is REPORTED rather than silently
 * truncated, and a visibility gate that matches the catalog's.
 */
@ExtendWith(MockitoExtension::class)
class FavoriteBulkServiceTest {

    @Mock lateinit var favoriteRepository: FavoriteRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var outboxService: OutboxService

    private lateinit var favoriteService: FavoriteService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clientUser = testUser(id = userId, role = Role.CLIENT)

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(n))

    private fun setId(entity: Any, value: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, value)
    }

    private fun master(
        masterId: UUID,
        favoritesCount: Int = 0,
        moderationStatus: MasterModerationStatus = MasterModerationStatus.APPROVED,
        isActive: Boolean = true,
        ownerStatus: UserStatus = UserStatus.ACTIVE,
    ): MasterProfile {
        val owner: User = testUser(
            id = UUID.randomUUID(),
            role = Role.MASTER,
            status = ownerStatus,
            telegramMasterChatId = 12345L,
        )
        val profile = MasterProfile(user = owner, displayName = "Master", city = "Moscow")
        profile.favoritesCount = favoritesCount
        profile.moderationStatus = moderationStatus
        profile.isActive = isActive
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        favoriteService = FavoriteService(
            favoriteRepository, masterProfileRepository, masterServiceRepository,
            masterPortfolioPhotoRepository, bookingRepository, auditService, outboxService,
            MasterVisibilityPolicy(MasterCatalogProperties()),
        )
    }

    /** Convenience: the account currently holds `existing`, and `available` are real, visible masters. */
    private fun given(existing: Set<UUID> = emptySet(), available: List<MasterProfile> = emptyList()) {
        whenever(favoriteRepository.findMasterIdsByUserId(userId)).thenReturn(existing)
        whenever(favoriteRepository.countByUserId(userId)).thenReturn(existing.size.toLong())
        whenever(masterProfileRepository.findAllByIdInWithUser(any())).thenReturn(available)
        // `save` is deliberately unstubbed: the service ignores its return value,
        // and stubbing it would trip strict-stub checks in the cases that write nothing.
    }

    /* ── empty / degenerate payloads ──────────────────────────────────── */

    @Test
    fun `empty payload is a no-op — no queries, no writes`() {
        val result = favoriteService.addFavoritesBulk(clientUser, emptyList())

        assertEquals(emptyList<UUID>(), result.added)
        assertEquals(emptyList<UUID>(), result.skipped)
        assertEquals(0, result.rejected.size)
        verifyNoInteractions(favoriteRepository, masterProfileRepository, auditService, outboxService)
    }

    /* ── duplicates ───────────────────────────────────────────────────── */

    @Test
    fun `the same id twice in the payload is added once and reported once`() {
        val m = id(10)
        given(available = listOf(master(m)))

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(m, m, m))

        assertEquals(listOf(m), result.added)
        assertEquals(emptyList<UUID>(), result.skipped)
        assertTrue(result.rejected.isEmpty())
        verify(favoriteRepository, times(1)).save(any<Favorite>())
        verify(masterProfileRepository, times(1)).incrementFavoritesCount(m)
    }

    @Test
    fun `a duplicate of an already-favourited id is reported once as skipped`() {
        val m = id(10)
        given(existing = setOf(m))

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(m, m))

        assertEquals(listOf(m), result.skipped)
        assertTrue(result.added.isEmpty())
        verify(favoriteRepository, never()).save(any<Favorite>())
    }

    /* ── idempotence ──────────────────────────────────────────────────── */

    @Test
    fun `an already-favourited master is skipped — never an error, never a second row`() {
        val had = id(10)
        val fresh = id(11)
        given(existing = setOf(had), available = listOf(master(fresh)))

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(had, fresh))

        assertEquals(listOf(fresh), result.added)
        assertEquals(listOf(had), result.skipped)
        assertTrue(result.rejected.isEmpty())
        verify(favoriteRepository, times(1)).save(any<Favorite>())
        verify(masterProfileRepository, never()).incrementFavoritesCount(had)
        // Exactly one audit event — the skipped id must not produce one.
        assertEquals(listOf(fresh.toString()), auditedEntityIds())
    }

    /** The `entityId` of every FAVORITE_ADDED audit event emitted, in order. */
    private fun auditedEntityIds(): List<String?> {
        val captor = argumentCaptor<String>()
        verify(auditService, atLeast(0)).log(
            action = eq("FAVORITE_ADDED"),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = captor.capture(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        return captor.allValues
    }

    /* ── cap ──────────────────────────────────────────────────────────── */

    @Test
    fun `going over MAX_FAVORITES is an explicit per-id rejection, not a silent truncation`() {
        val a = id(10)
        val b = id(11)
        whenever(favoriteRepository.findMasterIdsByUserId(userId)).thenReturn(emptySet())
        whenever(favoriteRepository.countByUserId(userId))
            .thenReturn((FavoriteService.MAX_FAVORITES - 1).toLong())
        whenever(masterProfileRepository.findAllByIdInWithUser(any()))
            .thenReturn(listOf(master(a), master(b)))

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(a, b))

        assertEquals(listOf(a), result.added)
        assertEquals(1, result.rejected.size)
        assertEquals(b, result.rejected[0].masterId)
        assertEquals(BulkFavoriteRejectionReason.LIMIT_REACHED, result.rejected[0].reason)
        verify(favoriteRepository, times(1)).save(any<Favorite>())
    }

    @Test
    fun `an account already at the cap rejects every id and writes nothing`() {
        val a = id(10)
        whenever(favoriteRepository.findMasterIdsByUserId(userId)).thenReturn(emptySet())
        whenever(favoriteRepository.countByUserId(userId))
            .thenReturn(FavoriteService.MAX_FAVORITES.toLong())
        whenever(masterProfileRepository.findAllByIdInWithUser(any())).thenReturn(listOf(master(a)))

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(a))

        assertTrue(result.added.isEmpty())
        assertEquals(BulkFavoriteRejectionReason.LIMIT_REACHED, result.rejected.single().reason)
        verify(favoriteRepository, never()).save(any<Favorite>())
    }

    /* ── invalid / invisible ids ──────────────────────────────────────── */

    @Test
    fun `an id with no master profile is rejected as NOT_FOUND`() {
        val ghost = id(99)
        given(available = emptyList())

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(ghost))

        assertEquals(BulkFavoriteRejectionReason.NOT_FOUND, result.rejected.single().reason)
        assertEquals(ghost, result.rejected.single().masterId)
        verify(favoriteRepository, never()).save(any<Favorite>())
    }

    @Test
    fun `a master that exists but is not publicly visible is rejected as NOT_AVAILABLE`() {
        val blocked = id(10)
        val paused = id(11)
        val banned = id(12)
        val hidden = id(13)
        given(
            available = listOf(
                master(blocked, moderationStatus = MasterModerationStatus.BLOCKED),
                master(paused, moderationStatus = MasterModerationStatus.PAUSED),
                master(banned, ownerStatus = UserStatus.BANNED),
                master(hidden, isActive = false),
            ),
        )

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(blocked, paused, banned, hidden))

        assertTrue(result.added.isEmpty())
        assertEquals(4, result.rejected.size)
        assertTrue(result.rejected.all { it.reason == BulkFavoriteRejectionReason.NOT_AVAILABLE })
        verify(favoriteRepository, never()).save(any<Favorite>())
    }

    @Test
    fun `an unknown id is NOT_FOUND even when the account is at the cap — the terminal reason wins`() {
        val ghost = id(99)
        whenever(favoriteRepository.findMasterIdsByUserId(userId)).thenReturn(emptySet())
        whenever(favoriteRepository.countByUserId(userId))
            .thenReturn(FavoriteService.MAX_FAVORITES.toLong())
        whenever(masterProfileRepository.findAllByIdInWithUser(any())).thenReturn(emptyList())

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(ghost))

        assertEquals(BulkFavoriteRejectionReason.NOT_FOUND, result.rejected.single().reason)
    }

    /* ── partial success ──────────────────────────────────────────────── */

    @Test
    fun `a mixed payload yields per-id verdicts, never a wholesale failure`() {
        val had = id(10)
        val ok = id(11)
        val ghost = id(12)
        val blocked = id(13)
        given(
            existing = setOf(had),
            available = listOf(master(ok), master(blocked, moderationStatus = MasterModerationStatus.BLOCKED)),
        )

        val result = favoriteService.addFavoritesBulk(clientUser, listOf(had, ok, ghost, blocked))

        assertEquals(listOf(ok), result.added)
        assertEquals(listOf(had), result.skipped)
        assertEquals(
            listOf(
                ghost to BulkFavoriteRejectionReason.NOT_FOUND,
                blocked to BulkFavoriteRejectionReason.NOT_AVAILABLE,
            ),
            result.rejected.map { it.masterId to it.reason },
        )
    }

    /* ── audit + milestone: one pass ──────────────────────────────────── */

    @Test
    fun `each added master gets the same FAVORITE_ADDED audit event as the single-add path`() {
        val m = id(10)
        given(available = listOf(master(m)))

        favoriteService.addFavoritesBulk(clientUser, listOf(m))

        verify(auditService).log(
            action = eq("FAVORITE_ADDED"),
            actorId = eq(userId),
            entityType = eq("MASTER_PROFILE"),
            entityId = eq(m.toString()),
            metadata = eq(FavoriteService.AUDIT_METADATA_BULK),
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `a milestone is evaluated once per added master and not at all for skipped ones`() {
        val crossing = id(10)
        val notCrossing = id(11)
        val had = id(12)
        given(
            existing = setOf(had),
            available = listOf(master(crossing, favoritesCount = 9), master(notCrossing, favoritesCount = 3)),
        )

        favoriteService.addFavoritesBulk(clientUser, listOf(had, crossing, notCrossing))

        verify(outboxService, times(1)).publish(any<DomainEvent.FavoriteMilestone>())
    }

    @Test
    fun `the whole batch reads the account state once, not once per id`() {
        val a = id(10)
        val b = id(11)
        val c = id(12)
        given(available = listOf(master(a), master(b), master(c)))

        favoriteService.addFavoritesBulk(clientUser, listOf(a, b, c))

        verify(favoriteRepository, times(1)).findMasterIdsByUserId(userId)
        verify(favoriteRepository, times(1)).countByUserId(userId)
        verify(masterProfileRepository, times(1)).findAllByIdInWithUser(any())
        verify(favoriteRepository, never()).existsByUserIdAndMasterId(any(), any())
    }
}
