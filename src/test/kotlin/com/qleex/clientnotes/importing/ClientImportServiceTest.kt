package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportRowAction
import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientImportServiceTest {

    @Mock lateinit var importDedupRepository: ImportDedupRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    private val parser = CsvClientParser()
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val existingClientId = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    @BeforeEach
    fun setUp() {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
    }

    private fun service(enabled: Boolean = true) =
        ClientImportService(parser, importDedupRepository, masterProfileRepository, ImportProperties(enabled = enabled))

    @Test
    fun `preview classifies CREATE LINK_EXISTING DUPLICATE_IN_FILE and SKIP`() {
        // Борис's phone is already this master's client → LINK_EXISTING.
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any()))
            .thenReturn(listOf(arrayOf<Any>("+79002223344", existingClientId)))

        val csv = """
            name,phone,email
            Анна,+79001112233,
            Борис,+79002223344,
            Галина,+79001112233,
            Дядя,,
            ,,only@x.ru
        """.trimIndent().toByteArray()

        val preview = service().preview(masterUser, csv)

        assertEquals(5, preview.totalRows)
        assertEquals(2, preview.toCreate) // Анна + Дядя(name-only)
        assertEquals(1, preview.toLink) // Борис
        assertEquals(2, preview.toSkip) // Галина(dup-in-file) + email-only(no identifier)

        fun row(name: String?) = preview.rows.first { it.name == name }
        assertEquals(ImportRowAction.CREATE, row("Анна").action)
        assertEquals(ImportRowAction.LINK_EXISTING, row("Борис").action)
        assertEquals(existingClientId, row("Борис").existingClientId)
        assertEquals(ImportRowAction.DUPLICATE_IN_FILE, row("Галина").action)
        assertEquals(ImportRowAction.CREATE, row("Дядя").action)
        assertEquals(ImportRowAction.SKIP, preview.rows.first { it.name == null }.action)
    }

    @Test
    fun `a phone already in the DB that also repeats in the file links once then flags repeats as duplicates`() {
        // Regression: the 1st occurrence LINKs; the 2nd+ must be DUPLICATE_IN_FILE, not extra LINKs
        // (the old ordering recorded the phone in seenInFile only on the CREATE path → over-counted).
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any()))
            .thenReturn(listOf(arrayOf<Any>("+79002223344", existingClientId)))

        val csv = "name,phone\nБорис,+79002223344\nБорис-2,+79002223344\nБорис-3,+79002223344".toByteArray()

        val preview = service().preview(masterUser, csv)

        assertEquals(1, preview.toLink)
        assertEquals(2, preview.toSkip) // the two repeats (DUPLICATE_IN_FILE count toward toSkip)
        assertEquals(0, preview.toCreate)
        assertEquals(ImportRowAction.LINK_EXISTING, preview.rows[0].action)
        assertEquals(existingClientId, preview.rows[0].existingClientId)
        assertEquals(ImportRowAction.DUPLICATE_IN_FILE, preview.rows[1].action)
        assertEquals(ImportRowAction.DUPLICATE_IN_FILE, preview.rows[2].action)
    }

    @Test
    fun `preview skips the dedup query when there are no phones`() {
        val csv = "name\nАнна\nБорис".toByteArray()

        val preview = service().preview(masterUser, csv)

        assertEquals(2, preview.toCreate)
        verify(importDedupRepository, never()).findExistingClientPhones(any(), any())
    }

    @Test
    fun `preview throws when the import flag is OFF`() {
        assertThrows<BusinessRuleException> {
            service(enabled = false).preview(masterUser, "name,phone\nАнна,+79001112233".toByteArray())
        }
        verify(importDedupRepository, never()).findExistingClientPhones(any(), any())
    }
}
