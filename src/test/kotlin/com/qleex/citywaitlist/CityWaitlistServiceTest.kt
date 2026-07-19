package com.qleex.citywaitlist

import com.qleex.citywaitlist.dto.CityWaitlistDemandDto
import com.qleex.citywaitlist.entity.CityWaitlistSubscription
import com.qleex.citywaitlist.repository.CityWaitlistSubscriptionRepository
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.Pageable
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class CityWaitlistServiceTest {

    @Mock lateinit var repository: CityWaitlistSubscriptionRepository

    private lateinit var service: CityWaitlistService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val rowId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    @BeforeEach
    fun setUp() {
        service = CityWaitlistService(repository)
    }

    private fun setId(entity: CityWaitlistSubscription, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @Test
    fun `anonymous subscribe persists a new row with null userId`() {
        whenever(repository.save(any<CityWaitlistSubscription>())).thenAnswer {
            (it.arguments[0] as CityWaitlistSubscription).also { e -> setId(e, rowId) }
        }

        val dto = service.subscribe(userId = null, cityName = "  Казань ", citySlug = "KAZAN", query = "маникюр")

        assertTrue(dto.subscribed)
        assertEquals(rowId, dto.id)
        assertEquals("Казань", dto.cityName) // trimmed + whitespace-collapsed

        val captor = argumentCaptor<CityWaitlistSubscription>()
        verify(repository).save(captor.capture())
        assertNull(captor.firstValue.userId)
        assertEquals("Казань", captor.firstValue.cityName)
        assertEquals("kazan", captor.firstValue.citySlug) // slug lower-cased
        assertEquals("маникюр", captor.firstValue.query)
        // Anonymous path never touches the authed-dedup lookup.
        verify(repository, never()).findAuthedMatch(any(), any(), any())
    }

    @Test
    fun `authenticated subscribe associates the userId and persists`() {
        whenever(repository.findAuthedMatch(eq(userId), any(), any())).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0L)
        whenever(repository.saveAndFlush(any<CityWaitlistSubscription>())).thenAnswer {
            (it.arguments[0] as CityWaitlistSubscription).also { e -> setId(e, rowId) }
        }

        val dto = service.subscribe(userId = userId, cityName = "Казань", citySlug = null, query = null)

        assertTrue(dto.subscribed)
        val captor = argumentCaptor<CityWaitlistSubscription>()
        verify(repository).saveAndFlush(captor.capture())
        assertEquals(userId, captor.firstValue.userId)
    }

    @Test
    fun `authenticated subscribe is idempotent — existing match returns same row, no insert`() {
        val existing = CityWaitlistSubscription(userId = userId, cityName = "Казань", citySlug = "kazan", query = null)
        setId(existing, rowId)
        whenever(repository.findAuthedMatch(eq(userId), any(), any())).thenReturn(existing)

        val dto = service.subscribe(userId = userId, cityName = "казань", citySlug = "kazan", query = null)

        assertEquals(rowId, dto.id)
        verify(repository, never()).saveAndFlush(any())
        verify(repository, never()).save(any())
    }

    @Test
    fun `authenticated subscribe throws when per-user cap reached`() {
        whenever(repository.findAuthedMatch(eq(userId), any(), any())).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(CityWaitlistService.MAX_SUBSCRIPTIONS_PER_USER)

        assertThrows(BusinessRuleException::class.java) {
            service.subscribe(userId = userId, cityName = "Казань", citySlug = null, query = null)
        }
        verify(repository, never()).saveAndFlush(any())
    }

    @Test
    fun `authenticated subscribe recovers idempotently when a concurrent insert wins the race`() {
        val winner = CityWaitlistSubscription(userId = userId, cityName = "Казань", citySlug = "kazan", query = null)
        setId(winner, rowId)
        // Pre-check misses; the cap is fine; our insert LOSES the unique race (@Transactional was
        // removed so the failed insert can't poison this connection); the recovery read then finds
        // the row the winner committed and we return it idempotently instead of a 500.
        whenever(repository.findAuthedMatch(eq(userId), any(), any()))
            .thenReturn(null)
            .thenReturn(winner)
        whenever(repository.countByUserId(userId)).thenReturn(0L)
        whenever(repository.saveAndFlush(any<CityWaitlistSubscription>()))
            .thenThrow(DataIntegrityViolationException("uq_city_waitlist_authed"))

        val dto = service.subscribe(userId = userId, cityName = "Казань", citySlug = null, query = null)

        assertEquals(rowId, dto.id)
        verify(repository, times(2)).findAuthedMatch(eq(userId), any(), any())
    }

    @Test
    fun `authenticated subscribe surfaces a business error if the race recovery still finds nothing`() {
        whenever(repository.findAuthedMatch(eq(userId), any(), any())).thenReturn(null)
        whenever(repository.countByUserId(userId)).thenReturn(0L)
        whenever(repository.saveAndFlush(any<CityWaitlistSubscription>()))
            .thenThrow(DataIntegrityViolationException("uq_city_waitlist_authed"))

        assertThrows(BusinessRuleException::class.java) {
            service.subscribe(userId = userId, cityName = "Казань", citySlug = null, query = null)
        }
    }

    @Test
    fun `demandByCity delegates to the aggregate query`() {
        val rows = listOf(
            CityWaitlistDemandDto("Казань", "kazan", 12L, Instant.parse("2026-07-18T10:00:00Z")),
            CityWaitlistDemandDto("Сочи", "sochi", 3L, Instant.parse("2026-07-17T10:00:00Z")),
        )
        whenever(repository.aggregateDemandByCity(any())).thenReturn(rows)

        assertEquals(rows, service.demandByCity())

        // Lock the anti-abuse bound: top MAX_DEMAND_CITIES from page 0, and NO Sort (the @Query's
        // own ORDER BY ranks it — a Pageable Sort would be appended and could conflict).
        val pageable = argumentCaptor<Pageable>()
        verify(repository).aggregateDemandByCity(pageable.capture())
        assertEquals(0, pageable.firstValue.pageNumber)
        assertEquals(CityWaitlistService.MAX_DEMAND_CITIES, pageable.firstValue.pageSize)
        assertTrue(pageable.firstValue.sort.isUnsorted)
    }
}
