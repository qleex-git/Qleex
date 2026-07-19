package com.qleex.integration

import com.qleex.clientnotes.ClientNoteService
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.clientnotes.importing.ClientImportService
import com.qleex.clientnotes.importing.repository.ImportBatchRepository
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource

/**
 * T1.2 — end-to-end import COMMIT on real PG + Redis: a CSV with a name-only contact and a new-phone
 * contact creates both, persists the batch, and BOTH surface in the CRM (via the read-model's
 * created_by stream — they have no booking/visit yet). Plus the Redis idempotency guard.
 */
@TestPropertySource(properties = ["app.clients.import.enabled=true"])
class ClientImportCommitIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var clientImportService: ClientImportService
    @Autowired lateinit var clientNoteService: ClientNoteService
    @Autowired lateinit var importBatchRepository: ImportBatchRepository

    @Test
    fun `commit creates a name-only stub + a new-phone client and both surface in the CRM`() {
        val setup = setupMasterWithSchedule()
        val csv = """
            name,phone
            Импорт ИмяОнли,
            Импорт Телефон,+79008887766
        """.trimIndent().toByteArray()

        val result = clientImportService.commit(setup.masterUser, csv, "commit-key-1", true)

        assertEquals(2, result.created)
        val batch = importBatchRepository.findById(result.batchId).orElseThrow()
        assertEquals(2, batch.createdCount, "batch records the created count")

        // Both appear in the CRM list via the created_by read-model stream, with 0 visits.
        val page = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.NAME_ASC, 0, 50)
        val names = page.content.map { it.name }
        assertTrue(names.contains("Импорт ИмяОнли"), "name-only stub must appear in CRM; got $names")
        assertTrue(names.contains("Импорт Телефон"), "new-phone client must appear in CRM; got $names")
        assertEquals(0L, page.content.first { it.name == "Импорт Телефон" }.totalVisits.toLong())
    }

    @Test
    fun `commit imports visit-history (last-visit + spend + note) and it surfaces in the CRM`() {
        val setup = setupMasterWithSchedule()
        val csv = "name,phone,note,последний визит,сумма\nИстория Клиент,+79007778899,постоянный,10.01.2026,30000".toByteArray()

        val res = clientImportService.commit(setup.masterUser, csv, "hist-it-key", true)
        assertEquals(1, res.created)

        val row = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.SPEND_DESC, 0, 50)
            .content.first { it.name == "История Клиент" }
        assertEquals(1L, row.totalVisits.toLong(), "one synthetic history visit")
        assertEquals(30000L, row.totalSpendRubles, "30000 ₽ imported spend") // kopecks/100
    }

    @Test
    fun `commit is idempotent — re-submitting the same key is rejected`() {
        val setup = setupMasterWithSchedule()
        val csv = "name,phone\nИдемп Клиент,+79001230000".toByteArray()

        val first = clientImportService.commit(setup.masterUser, csv, "dup-key", true)
        assertEquals(1, first.created)

        // Same (masterId, key) → the SETNX guard rejects the re-submit (no double-create).
        assertThrows<BusinessRuleException> {
            clientImportService.commit(setup.masterUser, csv, "dup-key", true)
        }
    }

    @Test
    fun `revertBatch deletes untouched import clients but keeps one with a booking, and is idempotent`() {
        val setup = setupMasterWithSchedule()
        val csv = """
            name,phone
            Откат ИмяОнли,
            Откат Телефон,+79005554433
        """.trimIndent().toByteArray()
        val res = clientImportService.commit(setup.masterUser, csv, "revert-key", true)
        assertEquals(2, res.created)

        // Give the phone client a real booking → revert must KEEP it (FK RESTRICT + real activity).
        val phoneClientId = clientNoteService
            .getClientList(setup.masterUser, null, null, null, ClientSort.NAME_ASC, 0, 50)
            .content.first { it.name == "Откат Телефон" }.clientId
        dataSource.connection.use { c ->
            c.createStatement().execute(
                "INSERT INTO bookings (client_id, master_id, service_id, starts_at, ends_at, " +
                    "service_price_snapshot_kopecks, deposit_percent_snapshot, booking_number, status) VALUES " +
                    "('$phoneClientId','${setup.masterId}','${setup.serviceId}','2026-07-01T10:00:00Z','2026-07-01T11:00:00Z', 100000, 0, 990777, 'CONFIRMED')",
            )
        }

        val revert = clientImportService.revertBatch(setup.masterUser, res.batchId)
        assertEquals(1, revert.deleted, "the untouched name-only stub is deleted")
        assertEquals(1, revert.skipped, "the booked phone client is kept")
        assertFalse(revert.alreadyReverted)

        // The untouched stub is gone from the CRM; the booked client remains.
        val after = clientNoteService.getClientList(setup.masterUser, null, null, null, ClientSort.NAME_ASC, 0, 50)
        val names = after.content.map { it.name }
        assertFalse(names.contains("Откат ИмяОнли"), "untouched stub must be deleted; got $names")
        assertTrue(names.contains("Откат Телефон"), "booked client must survive revert; got $names")

        // Second revert is a no-op.
        assertTrue(clientImportService.revertBatch(setup.masterUser, res.batchId).alreadyReverted)
    }
}
