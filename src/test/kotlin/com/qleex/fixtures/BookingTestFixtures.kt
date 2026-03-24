package com.qleex.fixtures

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import java.time.Instant
import java.util.UUID

object BookingTestFixtures {
    val DEFAULT_BOOKING_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000040")

    fun booking(
        client: User = testUser(role = Role.CLIENT),
        master: MasterProfile = MasterTestFixtures.masterProfile(),
        service: MasterService = MasterTestFixtures.masterService(master),
        status: BookingStatus = BookingStatus.PENDING,
        startsAt: Instant = Instant.parse("2026-06-01T10:00:00Z"),
        endsAt: Instant = Instant.parse("2026-06-01T11:00:00Z"),
        id: UUID = DEFAULT_BOOKING_ID,
    ): Booking {
        val booking = Booking(
            client = client, master = master, service = service,
            status = status, startsAt = startsAt, endsAt = endsAt,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, id)
        return booking
    }
}
