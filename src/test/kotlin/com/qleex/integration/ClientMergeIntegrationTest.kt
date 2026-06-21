package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.clientnotes.ClientMergeService
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.users.entity.User
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * T1.1 — exercises ClientMergeService against real Postgres (native repoint + the four UNIQUE
 * collision resolutions + tombstone + gates). Rows are seeded via raw JDBC (ids are our own UUIDs).
 */
class ClientMergeIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var clientMergeService: ClientMergeService

    private fun stub(masterId: UUID, name: String) = userRepository.save(
        User(role = Role.CLIENT, name = name).apply {
            contactKind = ContactKind.STUB
            createdByMasterId = masterId
        },
    )

    private fun sql(s: String) = dataSource.connection.use { it.createStatement().execute(s) }
    private fun queryString(s: String): String? = dataSource.connection.use { c ->
        c.createStatement().executeQuery(s).use { rs -> if (rs.next()) rs.getString(1) else null }
    }
    private fun count(s: String): Long = dataSource.connection.use { c ->
        c.createStatement().executeQuery(s).use { rs -> rs.next(); rs.getLong(1) }
    }

    @Test
    fun `merge text-merges notes, dedupes tags, repoints, tombstones the stub`() {
        val setup = setupMasterWithSchedule()
        val masterId = setup.masterId
        val stub = stub(masterId, "Гость")
        val survivor = stub(masterId, "Реальный") // second stub of this master → passes the survivor gate
        val stubId = stub.id!!
        val survivorId = survivor.id!!

        // Notes on both → UNIQUE (master_id, client_id) collision (text-merge expected).
        sql("INSERT INTO client_notes (master_id, client_id, note) VALUES ('$masterId','$survivorId','survivor-note')")
        sql("INSERT INTO client_notes (master_id, client_id, note) VALUES ('$masterId','$stubId','stub-note')")
        // Same tag on both → UNIQUE (master_id, client_id, tag_id) collision (dedupe expected).
        sql("INSERT INTO master_tags (master_id, name) VALUES ('$masterId','VIP')")
        val tagId = queryString("SELECT id FROM master_tags WHERE master_id='$masterId' LIMIT 1")
        sql("INSERT INTO client_tag_assignments (master_id, client_id, tag_id) VALUES ('$masterId','$survivorId','$tagId')")
        sql("INSERT INTO client_tag_assignments (master_id, client_id, tag_id) VALUES ('$masterId','$stubId','$tagId')")

        clientMergeService.merge(setup.masterUser, stubId, survivorId)

        // Tombstone.
        assertEquals(survivorId.toString(), queryString("SELECT merged_into_user_id FROM users WHERE id='$stubId'"))
        // Note text-merged into the survivor; the stub's note is gone.
        val survNote = queryString("SELECT note FROM client_notes WHERE client_id='$survivorId'")
        assertTrue(survNote != null && survNote.contains("survivor-note") && survNote.contains("stub-note"), "got: $survNote")
        assertEquals(0L, count("SELECT COUNT(*) FROM client_notes WHERE client_id='$stubId'"))
        // Tag deduped: survivor keeps exactly one assignment; stub has none.
        assertEquals(1L, count("SELECT COUNT(*) FROM client_tag_assignments WHERE client_id='$survivorId'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM client_tag_assignments WHERE client_id='$stubId'"))
    }

    @Test
    fun `merge of a stub created by another master is rejected`() {
        val setup = setupMasterWithSchedule()
        // A second, REAL master (the FK on created_by_master_id requires a genuine master_profiles row).
        val otherUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        masterProfileService.createProfile(
            otherUser,
            UpsertMasterProfileDto(displayName = "Чужой Мастер", city = "Moscow", timezone = "Europe/Moscow"),
        )
        val otherMasterId = masterProfileRepository.findByUserId(otherUser.id!!)!!.id!!

        val foreignStub = userRepository.save(
            User(role = Role.CLIENT).apply { contactKind = ContactKind.STUB; createdByMasterId = otherMasterId },
        )
        val survivor = stub(setup.masterId, "S")
        assertThrows(NotFoundException::class.java) {
            clientMergeService.merge(setup.masterUser, foreignStub.id!!, survivor.id!!)
        }
    }

    @Test
    fun `merge is idempotent for the same survivor`() {
        val setup = setupMasterWithSchedule()
        val stub = stub(setup.masterId, "Гость")
        val survivor = stub(setup.masterId, "Реальный")
        clientMergeService.merge(setup.masterUser, stub.id!!, survivor.id!!)
        clientMergeService.merge(setup.masterUser, stub.id!!, survivor.id!!) // no-op, no exception
        assertEquals(survivor.id.toString(), queryString("SELECT merged_into_user_id FROM users WHERE id='${stub.id}'"))
    }

    @Test
    fun `CLIENT_ID_TABLES covers every client_id FK to users (schema guard)`() {
        // Catches a future migration that adds a client_id→users FK without updating the merge list
        // (this is exactly how booking_chat_threads was initially missed).
        val fkTables = dataSource.connection.use { c ->
            c.createStatement().executeQuery(
                """
                SELECT DISTINCT tc.table_name
                FROM information_schema.table_constraints tc
                JOIN information_schema.key_column_usage kcu ON tc.constraint_name = kcu.constraint_name
                JOIN information_schema.constraint_column_usage ccu ON tc.constraint_name = ccu.constraint_name
                WHERE tc.constraint_type = 'FOREIGN KEY' AND kcu.column_name = 'client_id' AND ccu.table_name = 'users'
                """.trimIndent(),
            ).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }
        val missing = fkTables.toSet() - ClientMergeService.CLIENT_ID_TABLES.toSet()
        assertTrue(missing.isEmpty(), "client_id→users FK tables NOT handled by ClientMergeService.merge: $missing")
    }
}
