package com.qleex.bookings

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

class BookingDailyCapGuardTest {

    private val bookingRepository: BookingRepository = mock()
    private val entityManager: EntityManager = mock()
    private val guard = BookingDailyCapGuard(bookingRepository, entityManager)

    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val startsAt = Instant.parse("2026-03-16T10:00:00Z")

    private fun master(cap: Int?): MasterProfile {
        val p = MasterProfile(user = testUser(id = userId, role = Role.MASTER), displayName = "M", city = "Moscow", timezone = "UTC")
        val idField = p.javaClass.getDeclaredField("id").apply { isAccessible = true }
        idField.set(p, masterId)
        p.maxBookingsPerDay = cap
        return p
    }

    /** Stub the advisory-lock native query chain (returns a mock Query; `.singleResult` → null, ignored). */
    private fun stubLock() {
        val q: Query = mock()
        whenever(q.setParameter(any<String>(), any())).thenReturn(q)
        whenever(entityManager.createNativeQuery(any<String>())).thenReturn(q)
    }

    @Test
    fun `no cap is a no-op — no lock, no count query`() {
        guard.assertWithinDailyCap(master(cap = null), startsAt)
        verify(entityManager, never()).createNativeQuery(any<String>())
        verify(bookingRepository, never()).countNonCancelledForMasterOnDay(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `under the cap passes and acquires the advisory lock`() {
        stubLock()
        whenever(
            bookingRepository.countNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED), anyOrNull()),
        ).thenReturn(2L)

        assertDoesNotThrow { guard.assertWithinDailyCap(master(cap = 3), startsAt) }
        verify(entityManager).createNativeQuery(any<String>()) // lock acquired before counting
    }

    @Test
    fun `at the cap throws BusinessRuleException`() {
        stubLock()
        whenever(
            bookingRepository.countNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED), anyOrNull()),
        ).thenReturn(3L)

        val ex = assertThrows(BusinessRuleException::class.java) { guard.assertWithinDailyCap(master(cap = 3), startsAt) }
        assertTrue(ex.message!!.contains("лимит"))
    }

    @Test
    fun `excludeBookingId is forwarded to the count (same-day reschedule nets zero)`() {
        stubLock()
        val excludeId = UUID.randomUUID()
        whenever(bookingRepository.countNonCancelledForMasterOnDay(any(), any(), any(), any(), anyOrNull())).thenReturn(0L)

        guard.assertWithinDailyCap(master(cap = 5), startsAt, excludeBookingId = excludeId)

        verify(bookingRepository).countNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED), eq(excludeId))
    }
}
