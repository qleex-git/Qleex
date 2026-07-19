package com.qleex.clientnotes.importing

import com.qleex.audit.AuditService
import com.qleex.auth.registration.RegistrationService
import com.qleex.clientnotes.StubClientFactory
import com.qleex.clientnotes.importing.entity.ImportBatch
import com.qleex.clientnotes.importing.entity.ImportedVisit
import com.qleex.clientnotes.importing.dto.ImportOptions
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportRowAction
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportBatchRepository
import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientImportServiceTest {

    @Mock lateinit var importDedupRepository: ImportDedupRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var registrationService: RegistrationService
    @Mock lateinit var stubClientFactory: StubClientFactory
    @Mock lateinit var importBatchRepository: ImportBatchRepository
    @Mock lateinit var importedVisitRepository: com.qleex.clientnotes.importing.repository.ImportedVisitRepository
    @Mock lateinit var clientNoteService: com.qleex.clientnotes.ClientNoteService
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var redisTemplate: StringRedisTemplate
    @Mock lateinit var importTagWriter: ImportTagWriter
    @Mock lateinit var valueOps: ValueOperations<String, String>
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    // Dispatcher (CSV + vCard + xlsx) — CSV bytes route to CsvClientParser, so these tests are unchanged.
    private val parser = ClientFileParser(CsvClientParser(), VCardClientParser(), XlsxClientParser(CsvClientParser()))
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val existingClientId = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
    private val batchId = UUID.fromString("00000000-0000-0000-0000-0000000000ba")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    @BeforeEach
    fun setUp() {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        // No tag column in these fixtures — the writer resolves to "nothing to create, nothing known".
        whenever(importTagWriter.resolve(any(), any(), any()))
            .thenReturn(ImportTagWriter.ResolvedTags(emptyMap(), 0))
        whenever(importTagWriter.newTagNames(any(), any())).thenReturn(emptyList())
    }

    private fun service(enabled: Boolean = true) = ClientImportService(
        parser, importDedupRepository, masterProfileRepository, ImportProperties(enabled = enabled),
        registrationService, stubClientFactory, importBatchRepository, importedVisitRepository, clientNoteService,
        userRepository, auditService, objectMapper, redisTemplate, importTagWriter,
        com.qleex.clientnotes.StubContactProperties(),
    )

    // ───────────────────────── Phase 3: per-visit history ─────────────────────────

    private val visitsCsv = """
        Телефон;Дата визита;Услуга;Сумма
        +79002223344;15.03.2026;Стрижка;2500
        +79002223344;20.04.2026;Окрашивание;7000
        +79009998877;01.02.2026;Маникюр;1500
    """.trimIndent().toByteArray()

    private fun stubVisitsClient() {
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any()))
            .thenReturn(listOf(arrayOf<Any>("+79002223344", existingClientId)))
    }

    @Test
    fun `VISITS preview adds history to known clients and refuses to invent unknown ones`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(emptyList())

        val preview = service().preview(masterUser, visitsCsv, null, ImportOptions(mode = ImportMode.VISITS))

        assertEquals(ImportMode.VISITS, preview.mode)
        assertEquals(2, preview.toCreate) // two visits for the known client
        assertEquals(1, preview.toSkip) // the unknown phone — this mode never creates people
        assertEquals(ImportRowAction.VISIT_ADD, preview.rows[0].action)
        assertTrue(preview.rows[2].issues.any { it.contains("Клиент не найден") })
    }

    /**
     * The invariant that makes this mode safe to re-run: unlike client rows there is no phone to
     * dedup on, so without the natural-key check importing the same export twice would silently
     * double every client's history.
     */
    @Test
    fun `VISITS preview marks a visit we already recorded as a duplicate`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(
            listOf(
                arrayOf<Any>(
                    existingClientId,
                    java.time.LocalDate.of(2026, 3, 15).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
                    "Стрижка",
                ),
            ),
        )

        val preview = service().preview(masterUser, visitsCsv, null, ImportOptions(mode = ImportMode.VISITS))

        assertEquals(ImportRowAction.VISIT_DUPLICATE, preview.rows[0].action)
        assertEquals(ImportRowAction.VISIT_ADD, preview.rows[1].action)
        assertEquals(1, preview.toCreate)
    }

    @Test
    fun `VISITS commit writes one imported_visit per row and creates no clients`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(emptyList())
        stubRedisAcquire(true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer {
            val b = it.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(importedVisitRepository.save(any())).thenAnswer { it.arguments[0] }

        val result = service().commit(masterUser, visitsCsv, "visits-key", true, null, ImportOptions(mode = ImportMode.VISITS))

        assertEquals(2, result.visitsCreated)
        assertEquals(0, result.created)
        assertEquals(ImportMode.VISITS, result.mode)
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        verify(stubClientFactory, never()).createNameOnlyStub(any(), any(), anyOrNull())
        verify(importedVisitRepository, org.mockito.kotlin.times(2)).save(
            argThat<ImportedVisit> { priceKopecks == 250_000L || priceKopecks == 700_000L },
        )
    }

    @Test
    fun `VISITS commit does not re-add a visit that is already there`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(
            listOf(
                arrayOf<Any>(
                    existingClientId,
                    java.time.LocalDate.of(2026, 3, 15).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
                    "Стрижка",
                ),
            ),
        )
        stubRedisAcquire(true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer {
            val b = it.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(importedVisitRepository.save(any())).thenAnswer { it.arguments[0] }

        val result = service().commit(masterUser, visitsCsv, "visits-key-2", true, null, ImportOptions(mode = ImportMode.VISITS))

        assertEquals(1, result.visitsCreated)
        assertEquals(1, result.skippedDuplicateInFile)
    }

    /**
     * The two modes describe the SAME history at different resolutions: a CLIENTS import writes one
     * aggregate row («Импортированная история», total spend), a VISITS import writes the real visits.
     * client_visit_unified just SUMs whatever is there, so keeping both doubles the client's spend
     * and visit count in the CRM. The detailed version must supersede the placeholder.
     */
    @Test
    fun `VISITS commit replaces the aggregate history row so spend is not double-counted`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(emptyList())
        whenever(importedVisitRepository.deleteAggregates(eq(masterId), any(), any())).thenReturn(1)
        stubRedisAcquire(true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer {
            val b = it.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, mode = b.mode, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(importedVisitRepository.save(any())).thenAnswer { it.arguments[0] }

        val result = service().commit(masterUser, visitsCsv, "supersede-key", true, null, ImportOptions(mode = ImportMode.VISITS))

        assertEquals(1, result.aggregatesReplaced)
        verify(importedVisitRepository).deleteAggregates(
            eq(masterId),
            argThat { contains(existingClientId) },
            eq("Импортированная история"),
        )
    }

    @Test
    fun `preview surfaces a fuzzy name match as a hint, never as a link`() {
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        whenever(importDedupRepository.findExistingClientNames(eq(masterId), any())).thenReturn(emptyList())
        whenever(importDedupRepository.findSimilarClientNames(eq(masterId), any(), any(), any(), any()))
            .thenReturn(listOf(arrayOf<Any>("маша к", existingClientId, "Мария Кузнецова", 0.55)))

        val preview = service().preview(masterUser, "name,phone\nМаша К,+79001119999".toByteArray())

        val row = preview.rows.first()
        assertEquals(ImportRowAction.CREATE, row.action) // a hint must NEVER auto-link
        assertEquals(existingClientId, row.similarClientId)
        assertEquals("Мария Кузнецова", row.similarClientName)
        assertTrue(row.issues.any { it.contains("Похож на существующего") })
    }

    // ───────────────────────── preview ─────────────────────────

    @Test
    fun `preview classifies CREATE LINK_EXISTING DUPLICATE_IN_FILE and SKIP`() {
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
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any()))
            .thenReturn(listOf(arrayOf<Any>("+79002223344", existingClientId)))

        val csv = "name,phone\nБорис,+79002223344\nБорис-2,+79002223344\nБорис-3,+79002223344".toByteArray()

        val preview = service().preview(masterUser, csv)

        assertEquals(1, preview.toLink)
        assertEquals(2, preview.toSkip)
        assertEquals(0, preview.toCreate)
        assertEquals(ImportRowAction.LINK_EXISTING, preview.rows[0].action)
        assertEquals(existingClientId, preview.rows[0].existingClientId)
        assertEquals(ImportRowAction.DUPLICATE_IN_FILE, preview.rows[1].action)
        assertEquals(ImportRowAction.DUPLICATE_IN_FILE, preview.rows[2].action)
    }

    @Test
    fun `preview warns when name-only rows would blow the stub cap, before anything is written`() {
        // The cap is enforced by THROWING inside the single commit transaction, so hitting it at
        // write time discards the whole import. The master has to learn about it here.
        whenever(
            userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(
                eq(masterId), eq(com.qleex.users.enums.ContactKind.STUB),
            ),
        ).thenReturn(999L)

        val preview = service().preview(masterUser, "name\nАнна\nБорис\nВера".toByteArray())

        assertEquals(3, preview.toCreate)
        assertTrue(preview.warnings.any { it.contains("без телефона") }, "warnings: ${preview.warnings}")
    }

    @Test
    fun `preview does not warn when the stub cap has room`() {
        whenever(
            userRepository.countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(
                eq(masterId), eq(com.qleex.users.enums.ContactKind.STUB),
            ),
        ).thenReturn(0L)

        val preview = service().preview(masterUser, "name\nАнна\nБорис".toByteArray())

        assertTrue(preview.warnings.isEmpty())
    }

    @Test
    fun `preview skips the dedup query when there are no phones`() {
        val preview = service().preview(masterUser, "name\nАнна\nБорис".toByteArray())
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

    @Test
    fun `preview flags a CREATE row whose name already matches an existing client (soft warning, stays CREATE)`() {
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        whenever(importDedupRepository.findExistingClientNames(eq(masterId), any())).thenReturn(listOf("анна"))

        val preview = service().preview(masterUser, "name,phone\nАнна,+79001119999".toByteArray())

        val row = preview.rows.first { it.name == "Анна" }
        assertEquals(ImportRowAction.CREATE, row.action) // soft signal — never auto-links on a name
        assertTrue(row.issues.any { it.contains("дубль") })
    }

    @Test
    fun `preview marks a phone registered to a non-client account as SKIP not CREATE (matches commit)`() {
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        // +79005550000 belongs to some Qleex user, but is NOT this master's client → commit would skip it
        // (findOrCreateUser → !isNew → skippedExistingAccount), so the preview must SKIP it, not CREATE it.
        whenever(importDedupRepository.findRegisteredPhones(any())).thenReturn(listOf("+79005550000"))

        val preview = service().preview(masterUser, "name,phone\nНовый,+79001110000\nЧужой,+79005550000".toByteArray())

        assertEquals(1, preview.toCreate) // Новый — genuinely new phone
        assertEquals(0, preview.toLink)
        assertEquals(1, preview.toSkip) // Чужой — registered to another account
        val chuzhoy = preview.rows.first { it.name == "Чужой" }
        assertEquals(ImportRowAction.SKIP, chuzhoy.action)
        assertTrue(chuzhoy.issues.any { it.contains("Уже зарегистрирован") })
        assertEquals(ImportRowAction.CREATE, preview.rows.first { it.name == "Новый" }.action)
    }

    // ───────────────────────── commit ─────────────────────────

    private fun stubRedisAcquire(acquired: Boolean) {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(acquired)
    }

    @Test
    fun `commit creates new-phone + name-only clients, links existing, skips dup-existing-empty`() {
        stubRedisAcquire(true)
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any()))
            .thenReturn(listOf(arrayOf<Any>("+79002220000", existingClientId)))
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), eq("+79001110000"), any()))
            .thenReturn(testUser(id = UUID.randomUUID(), role = Role.CLIENT) to true) // brand new
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), eq("+79003330000"), any()))
            .thenReturn(testUser(id = UUID.randomUUID(), role = Role.CLIENT) to false) // existing global account
        whenever(stubClientFactory.createNameOnlyStub(eq(masterId), any(), anyOrNull()))
            .thenReturn(testUser(id = UUID.randomUUID(), role = Role.CLIENT))
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer { inv ->
            val b = inv.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, createdCount = b.createdCount, id = b.id ?: batchId)
        }

        val csv = """
            name,phone,email
            Новый,+79001110000,
            Существ,+79002220000,
            Дубль,+79001110000,
            Безтел,,
            Чужой,+79003330000,
            ,,only@x.ru
        """.trimIndent().toByteArray()

        val result = service().commit(masterUser, csv, "idem-key-1", true)

        assertEquals(batchId, result.batchId)
        assertEquals(2, result.created) // Новый (new phone) + Безтел (name-only)
        assertEquals(1, result.linked) // Существ
        assertEquals(1, result.skippedExistingAccount) // Чужой (existing global account, not adopted)
        assertEquals(1, result.skippedDuplicateInFile) // Дубль
        assertEquals(1, result.skippedEmpty) // email-only row
        verify(userRepository).save(any()) // only the one brand-new phone client is saved here
        verify(stubClientFactory).createNameOnlyStub(eq(masterId), eq("Безтел"), eq(batchId))
        verify(auditService).log(eq("CLIENT_BASE_IMPORTED"), eq(masterUserId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `commit keeps a phone registered elsewhere away from the insert path entirely`() {
        stubRedisAcquire(true)
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        whenever(importDedupRepository.findRegisteredPhones(any())).thenReturn(listOf("+79003330000"))
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), eq("+79001110000"), any()))
            .thenReturn(testUser(id = UUID.randomUUID(), role = Role.CLIENT) to true)
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer { inv ->
            val b = inv.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, createdCount = b.createdCount, id = b.id ?: batchId)
        }

        val csv = "name,phone\nНовый,+79001110000\nЧужой,+79003330000".toByteArray()
        val result = service().commit(masterUser, csv, "registered-key", true)

        assertEquals(1, result.created)
        assertEquals(1, result.skippedExistingAccount)
        // The point of the pre-query: a known-registered phone never attempts the lookup-then-insert,
        // so it cannot lose a race to a concurrent registration and doom the whole batch.
        verify(registrationService, never()).findOrCreateUser(any(), eq("+79003330000"), any())
    }

    @Test
    fun `a failed commit releases the idempotency key so the master can simply retry`() {
        stubRedisAcquire(true)
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        // The residual race: a phone in the file registers between our pre-query and our insert.
        whenever(importBatchRepository.save(any<ImportBatch>()))
            .thenThrow(DataIntegrityViolationException("duplicate key value violates unique constraint"))

        val ex = assertThrows<BusinessRuleException> {
            service().commit(masterUser, "name,phone\nАнна,+79001110000".toByteArray(), "doomed-key", true)
        }

        // Nothing was written (one transaction, total rollback), so blocking the retry for an hour would
        // punish the master for a failure that a re-upload fixes by itself.
        assertTrue(ex.message!!.contains("Ничего не сохранено"), ex.message)
        verify(redisTemplate).delete(argThat<String> { contains("doomed-key") })
    }

    @Test
    fun `commit attaches note + birthday + aggregate visit-history to a created client`() {
        stubRedisAcquire(true)
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        whenever(registrationService.findOrCreateUser(eq(AuthProvider.PHONE), any(), any()))
            .thenReturn(testUser(id = UUID.randomUUID(), role = Role.CLIENT) to true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer { inv ->
            val b = inv.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(importedVisitRepository.save(any())).thenAnswer { it.arguments[0] }

        // last-visit 15.03.2026, spend 15000₽ → 1 500 000 kopecks, 12 visits, a note.
        val csv = "name,phone,note,последний визит,сумма,визитов\nАнна,+79001110000,VIP-клиент,15.03.2026,15000,12".toByteArray()
        val result = service().commit(masterUser, csv, "hist-key", true)

        assertEquals(1, result.created)
        // note/birthday attached. fillEmptyOnly=false: the client was just created by this import,
        // so there is no earlier master-authored data to protect.
        verify(clientNoteService).upsertNote(any(), any(), any(), eq(false))
        verify(importedVisitRepository).save(
            argThat<ImportedVisit> { serviceName.contains("история") && priceKopecks == 1_500_000L },
        )
    }

    /**
     * A phone book is not a client base — it also holds family, the dentist and a taxi dispatcher.
     * The master unticks those in the preview, and the exclusion is enforced on the SERVER: a crafted
     * request must not be able to import a row the master rejected.
     */
    @Test
    fun `commit does not import rows the master unticked`() {
        stubRedisAcquire(true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer {
            val b = it.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, mode = b.mode, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(importDedupRepository.findExistingClientPhones(eq(masterId), any())).thenReturn(emptyList())
        whenever(registrationService.findOrCreateUser(any(), any(), any())).thenAnswer {
            testUser(id = UUID.randomUUID(), role = Role.CLIENT) to true
        }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val csv = "name,phone\nАнна,+79001110000\nСтоматолог,+79002220000\nБорис,+79003330000".toByteArray()
        val result = service().commit(
            masterUser, csv, "exclude-key", true, null,
            ImportOptions(excludedRows = setOf(2)), // row 2 = «Стоматолог»
        )

        assertEquals(2, result.created)
        assertEquals(1, result.excluded)
        verify(registrationService, org.mockito.kotlin.times(2)).findOrCreateUser(any(), any(), any())
        verify(registrationService, never()).findOrCreateUser(any(), eq("+79002220000"), any())
    }

    @Test
    fun `VISITS commit also honours the excluded rows`() {
        stubVisitsClient()
        whenever(importedVisitRepository.findVisitKeys(eq(masterId), any())).thenReturn(emptyList())
        stubRedisAcquire(true)
        whenever(importBatchRepository.save(any<ImportBatch>())).thenAnswer {
            val b = it.arguments[0] as ImportBatch
            ImportBatch(masterId = b.masterId, source = b.source, mode = b.mode, createdCount = b.createdCount, id = b.id ?: batchId)
        }
        whenever(importedVisitRepository.save(any())).thenAnswer { it.arguments[0] }

        val result = service().commit(
            masterUser, visitsCsv, "exclude-visits", true, null,
            ImportOptions(mode = ImportMode.VISITS, excludedRows = setOf(1)),
        )

        assertEquals(1, result.visitsCreated) // row 1 dropped, row 2 kept, row 3 has no client
        assertEquals(1, result.excluded)
    }

    @Test
    fun `commit is idempotent — a second submit with the same key is rejected, no batch created`() {
        stubRedisAcquire(false) // key already held → this is the re-submit
        assertThrows<BusinessRuleException> {
            service().commit(masterUser, "name,phone\nАнна,+79001110000".toByteArray(), "idem-key-1", true)
        }
        verify(importBatchRepository, never()).save(any())
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
    }

    @Test
    fun `commit throws when the import flag is OFF`() {
        assertThrows<BusinessRuleException> {
            service(enabled = false).commit(masterUser, "name,phone\nА,+79001110000".toByteArray(), "k", true)
        }
        verify(importBatchRepository, never()).save(any())
    }

    @Test
    fun `commit rejects a blank idempotency key`() {
        assertThrows<BusinessRuleException> {
            service().commit(masterUser, "name,phone\nА,+79001110000".toByteArray(), "  ", true)
        }
        verify(importBatchRepository, never()).save(any())
    }

    @Test
    fun `commit rejects an unconfirmed 152-FZ attestation before touching Redis or the DB`() {
        assertThrows<BusinessRuleException> {
            service().commit(masterUser, "name,phone\nА,+79001110000".toByteArray(), "consent-key", false)
        }
        verify(importBatchRepository, never()).save(any())
        verify(registrationService, never()).findOrCreateUser(any(), any(), any())
        verifyNoInteractions(redisTemplate)
    }

    // ───────────────────────── revert ─────────────────────────

    /**
     * A CLIENTS revert keeps clients the master has used since the import — and their imported
     * history must survive with them. Blanket-deleting the batch's visits would strip exactly the
     * clients the survivor guard exists to protect.
     */
    @Test
    fun `revert of a CLIENTS batch does not touch imported visits`() {
        val batch = ImportBatch(masterId = masterId, source = ImportSource.CSV, mode = ImportMode.CLIENTS, id = batchId)
        whenever(importBatchRepository.findByIdAndMasterId(batchId, masterId)).thenReturn(batch)
        whenever(userRepository.countByImportBatchId(batchId)).thenReturn(3L)
        val query = org.mockito.kotlin.mock<jakarta.persistence.Query>()
        whenever(query.setParameter(org.mockito.kotlin.eq("batchId"), any())).thenReturn(query)
        whenever(query.executeUpdate()).thenReturn(7)
        val em = org.mockito.kotlin.mock<jakarta.persistence.EntityManager>()
        whenever(em.createNativeQuery(any<String>())).thenReturn(query)
        val svc = service()
        val f = ClientImportService::class.java.getDeclaredField("em").apply { isAccessible = true }
        f.set(svc, em)

        val result = svc.revertBatch(masterUser, batchId)

        assertEquals(0, result.visitsDeleted)
        // Match the STATEMENT, not the table name: REVERT_DELETE_SQL legitimately mentions
        // imported_visit inside its NOT EXISTS survivor guards.
        verify(em, org.mockito.kotlin.never()).createNativeQuery(
            argThat<String> { contains("DELETE FROM imported_visit") },
        )
        assertEquals(7, result.deleted)
    }

    @Test
    fun `revert of a VISITS batch removes the visits it created`() {
        val batch = ImportBatch(masterId = masterId, source = ImportSource.CSV, mode = ImportMode.VISITS, id = batchId)
        whenever(importBatchRepository.findByIdAndMasterId(batchId, masterId)).thenReturn(batch)
        whenever(userRepository.countByImportBatchId(batchId)).thenReturn(0L)
        val query = org.mockito.kotlin.mock<jakarta.persistence.Query>()
        whenever(query.setParameter(org.mockito.kotlin.eq("batchId"), any())).thenReturn(query)
        whenever(query.executeUpdate()).thenReturn(5)
        val em = org.mockito.kotlin.mock<jakarta.persistence.EntityManager>()
        whenever(em.createNativeQuery(any<String>())).thenReturn(query)
        val svc = service()
        ClientImportService::class.java.getDeclaredField("em").apply { isAccessible = true }.set(svc, em)

        val result = svc.revertBatch(masterUser, batchId)

        assertEquals(5, result.visitsDeleted)
        verify(em).createNativeQuery(argThat<String> { contains("DELETE FROM imported_visit") })
    }

    @Test
    fun `revertBatch throws when the import flag is OFF`() {
        assertThrows<BusinessRuleException> { service(enabled = false).revertBatch(masterUser, batchId) }
        verify(importBatchRepository, never()).save(any())
    }

    @Test
    fun `revertBatch throws NotFound for an unknown or foreign batch`() {
        whenever(importBatchRepository.findByIdAndMasterId(batchId, masterId)).thenReturn(null)
        assertThrows<NotFoundException> { service().revertBatch(masterUser, batchId) }
    }

    @Test
    fun `revertBatch is idempotent — an already-reverted batch is a no-op`() {
        whenever(importBatchRepository.findByIdAndMasterId(batchId, masterId))
            .thenReturn(ImportBatch(masterId = masterId, source = ImportSource.CSV, revertedAt = Instant.now(), id = batchId))
        whenever(userRepository.countByImportBatchId(batchId)).thenReturn(3L)

        val result = service().revertBatch(masterUser, batchId)

        assertTrue(result.alreadyReverted)
        assertEquals(0, result.deleted)
        assertEquals(3, result.skipped)
        verify(importBatchRepository, never()).save(any())
    }
}
