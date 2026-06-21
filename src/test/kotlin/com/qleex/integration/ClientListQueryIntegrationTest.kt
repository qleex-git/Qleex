package com.qleex.integration

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.ClientNoteService
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * T0.2 — the master CRM list must surface a freshly-logged walk-in / off-platform client
 * immediately, before the visit is marked COMPLETED. Previously the list was COMPLETED-only,
 * so a master who logged an off-platform booking saw an empty client base — fatal for the
 * "free off-platform appointment book" pitch. visit/spend metrics stay COMPLETED-only.
 */
class ClientListQueryIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingRepository: BookingRepository

    @Autowired
    lateinit var clientNoteService: ClientNoteService

    @Autowired
    lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Test
    fun `client list includes a freshly-logged walk-in client before completion`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        // Client A — one COMPLETED past visit (1500 ₽).
        val completedClient = setup.clientUser
        bookingRepository.saveAndFlush(
            Booking(
                client = completedClient,
                master = master,
                service = service,
                startsAt = Instant.now().minus(7, ChronoUnit.DAYS),
                endsAt = Instant.now().minus(7, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        // Client B — a walk-in logged for later today, NOT yet completed (CONFIRMED).
        val walkInClient = userRepository.save(User(role = Role.CLIENT).apply { name = "Walk-in Аня" })
        bookingRepository.saveAndFlush(
            Booking(
                client = walkInClient,
                master = master,
                service = service,
                startsAt = Instant.now().plus(2, ChronoUnit.HOURS),
                endsAt = Instant.now().plus(3, ChronoUnit.HOURS),
                status = BookingStatus.CONFIRMED,
                source = BookingSource.WALK_IN,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        val page = clientNoteService.getClientList(
            setup.masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20,
        )
        val byId = page.content.associateBy { it.clientId }

        assertEquals(2, page.totalElements, "both the completed client and the not-yet-completed walk-in must appear")
        assertTrue(byId.containsKey(walkInClient.id), "walk-in client must be visible before completion")

        // The not-yet-completed walk-in: visible, but 0 completed visits / 0 spend, segment NEW.
        val walkIn = byId.getValue(walkInClient.id!!)
        assertEquals(0, walkIn.totalVisits, "a not-yet-completed walk-in counts 0 completed visits")
        assertEquals(0L, walkIn.totalSpendRubles)
        assertEquals(ClientSegment.NEW, walkIn.segment)

        // The completed client: real visit + spend counted.
        val completed = byId.getValue(completedClient.id!!)
        assertEquals(1, completed.totalVisits)
        assertEquals(1500L, completed.totalSpendRubles)
    }

    @Test
    fun `a client with only a CANCELLED booking is excluded`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        val cancelledOnlyClient = setup.clientUser
        bookingRepository.saveAndFlush(
            Booking(
                client = cancelledOnlyClient,
                master = master,
                service = service,
                startsAt = Instant.now().plus(1, ChronoUnit.DAYS),
                endsAt = Instant.now().plus(1, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.CANCELLED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        val page = clientNoteService.getClientList(
            setup.masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20,
        )
        assertEquals(0, page.totalElements, "a client with only a CANCELLED booking is not a CRM client")
    }

    @Test
    fun `client is searchable by phone and shows a masked-name fallback`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        // A nameless client identified only by phone (logged by number, no name typed).
        val phoneClient = userRepository.save(User(role = Role.CLIENT))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = phoneClient,
                provider = AuthProvider.PHONE,
                providerUserId = "+79991234567",
                verified = true,
            ),
        )
        bookingRepository.saveAndFlush(
            Booking(
                client = phoneClient,
                master = master,
                service = service,
                startsAt = Instant.now().minus(3, ChronoUnit.DAYS),
                endsAt = Instant.now().minus(3, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = 100_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        // Found by a phone fragment...
        val byPhone = clientNoteService.getClientList(
            setup.masterUser, null, "4567", null, ClientSort.LAST_VISIT_DESC, 0, 20,
        )
        assertEquals(1, byPhone.totalElements, "a nameless client must be findable by phone fragment")
        // ...and rendered as «Клиент …4567» since they have no name.
        assertEquals("Клиент …4567", byPhone.content.first().name)
    }

    private fun completed(
        client: User,
        master: com.qleex.masters.entity.MasterProfile,
        service: com.qleex.masters.entity.MasterService,
        daysAgo: Long,
        kopecks: Long,
    ) {
        bookingRepository.saveAndFlush(
            Booking(
                client = client,
                master = master,
                service = service,
                startsAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS),
                endsAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS).plus(30, ChronoUnit.MINUTES),
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = kopecks,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )
    }

    @Test
    fun `segment filter runs in SQL (no in-memory cap)`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        // LOYAL — 4 completed visits, most recent 10 days ago (not lapsed).
        val loyal = userRepository.save(User(role = Role.CLIENT).apply { name = "Loyal" })
        listOf(10L, 20L, 30L, 40L).forEach { d -> completed(loyal, master, service, d, 100_000) }
        // NEW — only a not-yet-completed walk-in (0 completed visits).
        val fresh = userRepository.save(User(role = Role.CLIENT).apply { name = "Fresh" })
        bookingRepository.saveAndFlush(
            Booking(
                client = fresh, master = master, service = service,
                startsAt = Instant.now().plus(2, ChronoUnit.HOURS),
                endsAt = Instant.now().plus(3, ChronoUnit.HOURS),
                status = BookingStatus.CONFIRMED, source = BookingSource.WALK_IN,
                servicePriceSnapshotKopecks = 100_000, bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        val loyalPage = clientNoteService.getClientList(setup.masterUser, null, null, ClientSegment.LOYAL, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(1, loyalPage.totalElements, "only the 4-visit client is LOYAL")
        assertEquals(loyal.id, loyalPage.content.first().clientId)

        val newPage = clientNoteService.getClientList(setup.masterUser, null, null, ClientSegment.NEW, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(1, newPage.totalElements, "only the 0-completed walk-in client is NEW")
        assertEquals(fresh.id, newPage.content.first().clientId)
    }

    @Test
    fun `spend sort + pagination run in SQL`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        val high = userRepository.save(User(role = Role.CLIENT).apply { name = "High" })
        val mid = userRepository.save(User(role = Role.CLIENT).apply { name = "Mid" })
        val low = userRepository.save(User(role = Role.CLIENT).apply { name = "Low" })
        completed(high, master, service, 5, 500_000)
        completed(mid, master, service, 6, 300_000)
        completed(low, master, service, 7, 100_000)

        val page0 = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.SPEND_DESC, 0, 2)
        assertEquals(3, page0.totalElements, "total is the full count across pages")
        assertEquals(2, page0.content.size)
        assertEquals(high.id, page0.content[0].clientId, "highest spender first")
        assertEquals(mid.id, page0.content[1].clientId)

        val page1 = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.SPEND_DESC, 1, 2)
        assertEquals(1, page1.content.size)
        assertEquals(low.id, page1.content[0].clientId, "lowest spender on the last page")
    }
}
