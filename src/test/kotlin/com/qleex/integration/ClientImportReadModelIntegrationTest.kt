package com.qleex.integration

import com.qleex.clientnotes.ClientNoteService
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.clientnotes.importing.entity.ImportedVisit
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportedVisitRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/**
 * T1.2b — verifies the `client_visit_unified` read-model: a client with ONLY imported visits (no
 * booking) surfaces in the CRM list with the imported history counted into visits/spend.
 */
class ClientImportReadModelIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var clientNoteService: ClientNoteService
    @Autowired lateinit var importedVisitRepository: ImportedVisitRepository

    @Test
    fun `imported-only client surfaces in the CRM list with its imported visits counted`() {
        val setup = setupMasterWithSchedule()
        val masterId = setup.masterId
        // A stub client with NO booking — only imported history.
        val stub = userRepository.save(
            User(role = Role.CLIENT, name = "Импорт Иван").apply {
                contactKind = ContactKind.STUB
                createdByMasterId = masterId
            },
        )
        importedVisitRepository.save(
            ImportedVisit(masterId = masterId, clientId = stub.id!!, serviceName = "Стрижка", startsAt = Instant.parse("2026-01-10T10:00:00Z"), priceKopecks = 150_000, source = ImportSource.CSV),
        )
        importedVisitRepository.save(
            ImportedVisit(masterId = masterId, clientId = stub.id!!, serviceName = "Маникюр", startsAt = Instant.parse("2026-02-10T10:00:00Z"), priceKopecks = 200_000, source = ImportSource.CSV),
        )

        val page = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)

        val row = page.content.find { it.clientId == stub.id }
        assertNotNull(row, "an imported-only client (no booking) must appear in the CRM list")
        assertEquals(2L, row!!.totalVisits.toLong(), "both imported visits must be counted")
    }

    @Test
    fun `a COMPLETED booking still surfaces the client with the visit counted (bookings arm)`() {
        // Regression: the rewritten agg-CTE must reproduce the prior bookings-only behaviour.
        val setup = setupMasterWithSchedule()
        val clientId = setup.clientUser.id!!
        dataSource.connection.use { c ->
            c.createStatement().execute(
                "INSERT INTO bookings (client_id, master_id, service_id, starts_at, ends_at, " +
                    "service_price_snapshot_kopecks, deposit_percent_snapshot, booking_number, status) VALUES " +
                    "('$clientId','${setup.masterId}','${setup.serviceId}','2026-03-01T10:00:00Z','2026-03-01T11:00:00Z', 250000, 0, 990001, 'COMPLETED')",
            )
        }

        val page = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)

        val row = page.content.find { it.clientId == clientId }
        assertNotNull(row, "a client with a completed booking must appear")
        assertEquals(1L, row!!.totalVisits.toLong(), "the completed booking must count as one visit")
    }
}
