package com.qleex.salons

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.HealthLevel
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.teamchat.TeamChatMessageRepository
import com.qleex.salons.teamchat.TeamChatThreadRepository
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
import java.util.*

@ExtendWith(MockitoExtension::class)
class SalonHealthServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var threadRepository: TeamChatThreadRepository

    @Mock lateinit var messageRepository: TeamChatMessageRepository

    private lateinit var service: SalonHealthService

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clock = Clock.fixed(Instant.parse("2025-07-01T12:00:00Z"), ZoneOffset.UTC)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        service = SalonHealthService(salonRepository, salonMasterRepository, bookingRepository, threadRepository, messageRepository, clock)
    }

    @Test
    fun `healthy salon returns high score`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = Salon(name = "Test Salon", owner = owner)
        setId(salon, salonId)
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))

        val masterId = UUID.randomUUID()
        val master = SalonMaster(displayName = "Master 1", salon = salon)
        setId(master, masterId)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(master))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(eq(listOf(masterId)), any()))
            .thenReturn(10L)
        whenever(bookingRepository.countCancelledBySalonMasterIdsAndCancelledByAfter(eq(listOf(masterId)), eq(com.qleex.bookings.enums.CancelledBy.MASTER), any()))
            .thenReturn(1L)
        whenever(threadRepository.findBySalonId(salonId)).thenReturn(null)

        val result = service.computeHealth(salonId)

        assertEquals(HealthLevel.HEALTHY, result.level)
        assertTrue(result.score >= 70)
    }

    @Test
    fun `no masters returns low score`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = Salon(name = "Empty Salon", owner = owner)
        setId(salon, salonId)
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(emptyList())
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(eq(emptyList()), any()))
            .thenReturn(0L)
        whenever(threadRepository.findBySalonId(salonId)).thenReturn(null)

        val result = service.computeHealth(salonId)

        assertTrue(result.score < 70)
        assertTrue(result.signals.any { "мастеров" in it.lowercase() })
    }

    @Test
    fun `not found throws`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            service.computeHealth(salonId)
        }
    }
}
