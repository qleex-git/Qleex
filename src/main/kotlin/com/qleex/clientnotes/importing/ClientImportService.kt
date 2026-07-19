package com.qleex.clientnotes.importing

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.registration.RegistrationService
import com.qleex.clientnotes.StubClientFactory
import com.qleex.users.enums.ContactKind
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.dto.ImportOptions
import com.qleex.clientnotes.importing.dto.ImportPreviewDto
import com.qleex.clientnotes.importing.dto.ImportPreviewRowDto
import com.qleex.clientnotes.importing.dto.ImportResultDto
import com.qleex.clientnotes.importing.dto.ImportRevertResultDto
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.clientnotes.importing.dto.ParsedClientRow
import com.qleex.clientnotes.importing.entity.ImportBatch
import com.qleex.clientnotes.importing.entity.ImportedVisit
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportRowAction
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportBatchRepository
import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.clientnotes.importing.repository.ImportedVisitRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * T1.2 — client-base import. Two stages: a read-only [preview] (dry-run classification, no writes)
 * and [commit] (creates clients under an import_batch). Gated behind `app.clients.import.enabled`.
 *
 * Commit semantics per CREATE row: a brand-new phone → a promotable client (findOrCreateUser, name +
 * created_by stamped); a name-only row → a STUB (cap-checked); a phone that is an EXISTING Qleex
 * account NOT already this master's client is NOT adopted (skipped) — only a booking or an explicit
 * action may pull a real account into a master's CRM. Created clients surface in the CRM via the
 * read-model's created_by stream.
 */
@Service
class ClientImportService(
    private val clientFileParser: ClientFileParser,
    private val importDedupRepository: ImportDedupRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val importProperties: ImportProperties,
    private val registrationService: RegistrationService,
    private val stubClientFactory: StubClientFactory,
    private val importBatchRepository: ImportBatchRepository,
    private val importedVisitRepository: ImportedVisitRepository,
    private val clientNoteService: com.qleex.clientnotes.ClientNoteService,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
    private val importTagWriter: ImportTagWriter,
    private val stubContactProperties: com.qleex.clientnotes.StubContactProperties,
) {

    @PersistenceContext
    private lateinit var em: EntityManager

    @Transactional(readOnly = true)
    fun preview(
        masterUser: User,
        bytes: ByteArray,
        mapping: ImportMapping? = null,
        options: ImportOptions = ImportOptions.DEFAULT,
    ): ImportPreviewDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        val masterId = resolveMasterId(masterUser)

        val parsed = clientFileParser.parse(bytes, mapping)
        if (options.mode == ImportMode.VISITS) return previewVisits(masterId, parsed)

        // Batch phone dedup against this master's existing clients (one query, not per-row).
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)
        // Batch name dedup (soft): names that already match one of this master's clients → warn on a
        // CREATE row (never auto-link on a name). One query.
        val nameLowers = parsed.rows.mapNotNull { it.name?.lowercase()?.takeIf { n -> n.isNotBlank() } }.toSet()
        val existingNames = if (nameLowers.isEmpty()) emptySet() else importDedupRepository.findExistingClientNames(masterId, nameLowers).toHashSet()
        // Global account dedup: phones already belonging to SOME Qleex user (any master) via a PHONE
        // identity. Commit won't adopt these to this master (privacy), so a CREATE-looking row whose phone
        // is registered-elsewhere is SKIP — keeps the preview counts honest vs the committed outcome.
        val registeredElsewherePhones =
            if (phones.isEmpty()) emptySet() else importDedupRepository.findRegisteredPhones(phones).toHashSet()
        // Fuzzy name dedup: catches «Маша К.» vs «Мария Кузнецова», which exact matching never will.
        // A soft signal only — we never auto-link on a name, however close it looks.
        val similarByName = lookupSimilarNames(masterId, parsed.rows.mapNotNull { it.name })

        val seenInFile = HashSet<String>()
        val rows = parsed.rows.map { r ->
            val phone = r.phoneE164
            val existingId = phone?.let { existing[it] }
            // Record the phone FIRST (for every phone-bearing row), so a phone repeated within the
            // file is flagged DUPLICATE_IN_FILE on its 2nd+ occurrence EVEN WHEN the 1st was LINK_EXISTING.
            val repeatedInFile = phone != null && !seenInFile.add(phone)
            // Registered to some account that is NOT this master's client → commit skips it, so do we
            // (mirrors commit's `findOrCreateUser → !isNew → skippedExisting`). Checked after the
            // master-scoped LINK_EXISTING so a client the master already serves still links.
            val registeredElsewhere = existingId == null && phone != null && registeredElsewherePhones.contains(phone)
            val action = when {
                !r.usable -> ImportRowAction.SKIP
                repeatedInFile -> ImportRowAction.DUPLICATE_IN_FILE
                existingId != null -> ImportRowAction.LINK_EXISTING
                registeredElsewhere -> ImportRowAction.SKIP // existing Qleex account, not this master's client
                else -> ImportRowAction.CREATE // a new phone, or a name-only row (nothing to dedup)
            }
            val nameClash = action == ImportRowAction.CREATE && r.name != null && existingNames.contains(r.name.lowercase())
            val similar = if (action == ImportRowAction.CREATE && !nameClash) {
                r.name?.let { similarByName[it.lowercase()] }
            } else {
                null
            }
            val issues = when {
                registeredElsewhere -> r.issues + "Уже зарегистрирован в Qleex — будет пропущен (дубль не создаётся)"
                nameClash -> r.issues + "Возможный дубль: клиент с таким именем уже есть — проверьте перед импортом"
                similar != null ->
                    r.issues + "Похож на существующего клиента «${similar.name}» — проверьте перед импортом"
                else -> r.issues
            }
            ImportPreviewRowDto(
                rowNumber = r.rowNumber, name = r.name, phone = r.phoneRaw, email = r.email,
                action = action,
                existingClientId = if (action == ImportRowAction.LINK_EXISTING) existingId else null,
                degraded = r.degraded, issues = issues,
                similarClientId = similar?.clientId, similarClientName = similar?.name,
            )
        }

        return ImportPreviewDto(
            totalRows = parsed.totalRows,
            truncated = parsed.truncated,
            mappedColumns = parsed.mappedColumns,
            toCreate = rows.count { it.action == ImportRowAction.CREATE },
            toLink = rows.count { it.action == ImportRowAction.LINK_EXISTING },
            toSkip = rows.count { it.action == ImportRowAction.SKIP || it.action == ImportRowAction.DUPLICATE_IN_FILE },
            degraded = rows.count { it.degraded },
            rows = rows,
            sheetIndex = parsed.sheetIndex,
            headerRow = parsed.headerRow,
            newTags = importTagWriter.newTagNames(masterId, parsed.rows.flatMap { it.tags }),
            warnings = buildWarnings(masterId, rows, parsed.rows),
        )
    }

    /**
     * [consentConfirmed] is the master's 152-ФЗ attestation from the upload screen: they are the
     * оператор ПДн of this list, hold a lawful basis for it, and are instructing Qleex to process it
     * on their behalf (ч. 3 ст. 6). It gates the commit (never the dry-run [preview], which writes
     * nothing) and is recorded in the audit trail together with the file's SHA-256 — we never store
     * the file itself, so the digest is the only durable link between the attestation and the upload.
     */
    @Transactional
    fun commit(
        masterUser: User,
        bytes: ByteArray,
        idempotencyKey: String,
        consentConfirmed: Boolean,
        mapping: ImportMapping? = null,
        options: ImportOptions = ImportOptions.DEFAULT,
    ): ImportResultDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        if (!consentConfirmed) {
            throw BusinessRuleException("Подтвердите законное основание на обработку данных этих клиентов")
        }
        if (idempotencyKey.isBlank()) throw BusinessRuleException("Не указан ключ идемпотентности импорта")
        val masterId = resolveMasterId(masterUser)

        // Parse + dedup BEFORE reserving the idempotency key, so a bad file (parse error) doesn't
        // burn the key and block a corrected retry.
        val parsed = clientFileParser.parse(bytes, mapping)
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)

        // One commit per (master, key). The common double-submit is rejected here; name-only stubs
        // have no phone to dedup, so without this a re-submit would duplicate them. Reserved for 1h;
        // a mid-commit rollback leaves the key set (a deliberate, time-boxed false-block — the master
        // retries with a fresh key), which is preferable to risking a duplicate-creating retry.
        val idemKey = "import-commit:$masterId:${idempotencyKey.take(120)}"
        if (redisTemplate.opsForValue().setIfAbsent(idemKey, "1", Duration.ofHours(1)) != true) {
            throw BusinessRuleException("Этот импорт уже обрабатывается или уже выполнен")
        }

        return releasingKeyOnFailure(idemKey) {
            commitClients(masterUser, masterId, bytes, parsed, phones, existing, options)
        }
    }

    /**
     * Everything after the idempotency key is reserved. On ANY failure the key is released: this whole
     * method is one transaction, so a throw means NOTHING was written — keeping the key would false-block
     * the master for a full hour on an attempt that changed nothing, and the natural reaction (re-upload
     * the same file) would be rejected as "уже выполнен" when in fact it never ran.
     *
     * A retry is safe precisely because the rollback is total; the duplicate risk the key guards against
     * only exists for an attempt that DID commit, and that path never reaches this handler.
     */
    private inline fun <T> releasingKeyOnFailure(idemKey: String, block: () -> T): T =
        try {
            block()
        } catch (e: Exception) {
            // A Redis hiccup here must not replace the real cause with a connection error.
            runCatching { redisTemplate.delete(idemKey) }
            throw when (e) {
                is DataIntegrityViolationException -> BusinessRuleException(
                    "Импорт не выполнен: один из телефонов в файле в этот момент зарегистрировался в Qleex. " +
                        "Ничего не сохранено — загрузите файл ещё раз, эта строка будет пропущена.",
                )
                else -> e
            }
        }

    @Suppress("LongParameterList")
    private fun commitClients(
        masterUser: User,
        masterId: UUID,
        bytes: ByteArray,
        parsed: CsvParseResult,
        phones: Set<String>,
        existing: Map<String, UUID>,
        options: ImportOptions,
    ): ImportResultDto {

        // The stub cap is enforced by StubClientFactory THROWING, and commit() is one transaction:
        // hitting it on row 340 of 500 would roll back the 339 clients already created plus every
        // tag and enrichment in this batch. Refuse up front instead, before anything is written —
        // the preview warns about this, but a master can proceed past a warning, and the headroom
        // can also be eaten between preview and commit by a walk-in or a second import.
        requireStubHeadroom(masterId, parsed.rows, options)

        val batch = importBatchRepository.save(
            ImportBatch(masterId = masterId, source = parsed.format, mode = options.mode),
        )
        val batchId = requireNotNull(batch.id)

        if (options.mode == ImportMode.VISITS) {
            return commitVisits(masterUser, masterId, batchId, parsed, bytes, options)
        }

        // Tags are resolved ONCE for the whole file (creating the missing ones only if the master
        // ticked the box) — per-row creation would re-query for every repeated category name.
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")
        val resolvedTags = importTagWriter.resolve(master, parsed.rows.flatMap { it.tags }, options.createTags)

        // Phones that already belong to SOME Qleex account. `findOrCreateUser` would report the same
        // thing one row at a time, but only by attempting the lookup-then-insert dance for each of
        // them; resolving the set up front keeps those rows away from the insert path entirely, so the
        // only rows that can still lose the race to a concurrent registration are the genuinely new
        // ones. This is also the exact query the preview used, so the counts it promised hold.
        val registeredElsewhere =
            if (phones.isEmpty()) emptySet() else importDedupRepository.findRegisteredPhones(phones).toHashSet()

        val seenInFile = HashSet<String>()
        var created = 0
        var linked = 0
        var updated = 0
        var tagsAssigned = 0
        var excluded = 0
        var skippedExisting = 0
        var skippedDuplicate = 0
        var skippedEmpty = 0

        for (r in parsed.rows) {
            // Unticked in the preview → not imported, and not counted as anything else.
            if (options.isExcluded(r.rowNumber)) {
                excluded++
                continue
            }
            val phone = r.phoneE164
            val repeatedInFile = phone != null && !seenInFile.add(phone)
            when {
                !r.usable -> skippedEmpty++
                repeatedInFile -> skippedDuplicate++
                phone != null && existing.containsKey(phone) -> {
                    // Already this master's client. Enrich rather than merely count: importing a
                    // phone book and then a full CRM export is the normal path, and the second file
                    // is expected to fill in what the first one lacked.
                    linked++
                    val clientId = requireNotNull(existing[phone])
                    // "Не дополнять существующих" must mean exactly that — tags are client data too,
                    // so they follow the same switch instead of sneaking in behind it.
                    if (options.updateExisting) {
                        if (applyCardFields(masterUser, clientId, r, fillEmptyOnly = !options.overwriteExisting)) {
                            updated++
                        }
                        tagsAssigned += assignRowTags(master, clientId, r, resolvedTags.byLowerName)
                    }
                }
                phone != null && phone in registeredElsewhere -> {
                    skippedExisting++ // existing Qleex account, not this master's client → don't adopt
                }
                phone != null -> {
                    val (user, isNew) = registrationService.findOrCreateUser(AuthProvider.PHONE, phone, AccountContext.CLIENT)
                    if (!isNew) {
                        skippedExisting++ // existing Qleex account, not this master's client → don't adopt
                    } else {
                        user.name = r.name
                        user.createdByMasterId = masterId
                        user.importBatchId = batchId
                        userRepository.save(user)
                        attachHistory(masterUser, requireNotNull(user.id), r, masterId, batchId, parsed.format)
                        tagsAssigned += assignRowTags(master, requireNotNull(user.id), r, resolvedTags.byLowerName)
                        created++
                    }
                }
                else -> {
                    // name-only row → cap-checked STUB tagged with this batch (usable ⇒ name non-null here)
                    val stub = stubClientFactory.createNameOnlyStub(masterId, requireNotNull(r.name), batchId)
                    attachHistory(masterUser, requireNotNull(stub.id), r, masterId, batchId, parsed.format)
                    tagsAssigned += assignRowTags(master, requireNotNull(stub.id), r, resolvedTags.byLowerName)
                    created++
                }
            }
        }

        batch.createdCount = created
        importBatchRepository.save(batch)

        auditService.log(
            "CLIENT_BASE_IMPORTED", masterUser.id, "IMPORT_BATCH", batchId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "masterId" to masterId.toString(), "created" to created.toString(),
                    "linked" to linked.toString(), "skippedExistingAccount" to skippedExisting.toString(),
                    "skippedDuplicateInFile" to skippedDuplicate.toString(), "skippedEmpty" to skippedEmpty.toString(),
                    "excludedByMaster" to excluded.toString(),
                    // 152-ФЗ поручение: who attested, for which exact file. The file is never stored.
                    "consentConfirmed" to "true", "fileSha256" to sha256Hex(bytes),
                    "source" to parsed.format.name, "updated" to updated.toString(),
                    "tagsCreated" to resolvedTags.created.toString(),
                ),
            ),
        )
        return ImportResultDto(
            batchId, created, linked, skippedExisting, skippedDuplicate, skippedEmpty,
            updated = updated, tagsCreated = resolvedTags.created, tagsAssigned = tagsAssigned,
            tagsSkippedByCap = resolvedTags.skippedByCap, excluded = excluded,
        )
    }

    /**
     * Write the client-card attributes a competing CRM exported (birthday, note, gender, discount,
     * card, second phone). Returns true when there was anything to write at all.
     *
     * [fillEmptyOnly] is the default for an existing client: the file is almost always OLDER than
     * what the master has typed into Qleex, so it may fill blanks but must not overwrite their work
     * unless they explicitly asked for that.
     */
    private fun applyCardFields(masterUser: User, clientId: UUID, r: ParsedClientRow, fillEmptyOnly: Boolean): Boolean {
        val dto = UpsertClientNoteDto(
            note = r.note,
            birthday = r.birthday,
            gender = r.gender,
            discountPercent = r.discountPercent,
            cardNumber = r.cardNumber,
            phoneExtra = r.phoneExtraE164,
        )
        val hasSomething = listOfNotNull(
            dto.note, dto.birthday, dto.gender, dto.discountPercent, dto.cardNumber, dto.phoneExtra,
        ).isNotEmpty()
        if (!hasSomething) return false
        clientNoteService.upsertNote(masterUser, clientId, dto, fillEmptyOnly = fillEmptyOnly)
        return true
    }

    private fun assignRowTags(
        master: MasterProfile,
        clientId: UUID,
        r: ParsedClientRow,
        tags: Map<String, com.qleex.clientnotes.entity.MasterTag>,
    ): Int {
        if (r.tags.isEmpty() || tags.isEmpty()) return 0
        val client = userRepository.findById(clientId).orElse(null) ?: return 0
        return importTagWriter.assign(master, client, r.tags, tags)
    }

    /**
     * VISITS-mode dry run. Every row is one visit for a client that must ALREADY exist — this mode
     * never creates people, so a row whose phone we don't know is reported rather than invented.
     */
    private fun previewVisits(masterId: UUID, parsed: CsvParseResult): ImportPreviewDto {
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)
        val known = existingVisitKeys(masterId, existing.values.toSet())

        val seenInFile = HashSet<String>()
        val rows = parsed.rows.map { r ->
            val clientId = r.phoneE164?.let { existing[it] }
            val startsAt = r.lastVisitAt?.atStartOfDay(ZoneOffset.UTC)?.toInstant()
            val service = visitServiceName(r)
            val key = if (clientId != null && startsAt != null) VisitKey(clientId, startsAt, service) else null

            val action = when {
                clientId == null -> ImportRowAction.SKIP
                startsAt == null -> ImportRowAction.SKIP
                key in known -> ImportRowAction.VISIT_DUPLICATE
                key != null && !seenInFile.add(key.toString()) -> ImportRowAction.VISIT_DUPLICATE
                else -> ImportRowAction.VISIT_ADD
            }
            val issues = when {
                clientId == null && r.phoneE164 == null ->
                    r.issues + "Нет телефона — визит не к кому привязать"
                clientId == null -> r.issues + "Клиент не найден — сначала импортируйте клиентов"
                startsAt == null -> r.issues + "Нет даты визита — строка пропущена"
                action == ImportRowAction.VISIT_DUPLICATE -> r.issues + "Такой визит уже есть — не будет продублирован"
                else -> r.issues
            }
            ImportPreviewRowDto(
                rowNumber = r.rowNumber, name = r.name, phone = r.phoneRaw, email = r.email,
                action = action, existingClientId = clientId, degraded = r.degraded, issues = issues,
            )
        }

        return ImportPreviewDto(
            totalRows = parsed.totalRows,
            truncated = parsed.truncated,
            mappedColumns = parsed.mappedColumns,
            toCreate = rows.count { it.action == ImportRowAction.VISIT_ADD },
            toLink = 0,
            toSkip = rows.count { it.action == ImportRowAction.SKIP || it.action == ImportRowAction.VISIT_DUPLICATE },
            degraded = rows.count { it.degraded },
            rows = rows,
            sheetIndex = parsed.sheetIndex,
            headerRow = parsed.headerRow,
            mode = ImportMode.VISITS,
        )
    }

    /** VISITS-mode write. Adds only visits; clients, tags and card fields are untouched. */
    private fun commitVisits(
        masterUser: User,
        masterId: UUID,
        batchId: UUID,
        parsed: CsvParseResult,
        bytes: ByteArray,
        options: ImportOptions,
    ): ImportResultDto {
        val phones = parsed.rows.mapNotNull { it.phoneE164 }.toSet()
        val existing = lookupExistingByPhone(masterId, phones)
        val known = existingVisitKeys(masterId, existing.values.toSet()).toMutableSet()

        var visitsCreated = 0
        var skippedDuplicate = 0
        var skippedNoClient = 0
        var excludedVisits = 0

        // A CLIENTS import writes ONE aggregate row per client («Импортированная история», total
        // spend). Real per-visit rows describe that same history in detail, so keeping both would
        // double the client's spend and visit count in the CRM — client_visit_unified simply SUMs
        // them. The detailed version wins; the placeholder goes.
        val supersededClients = parsed.rows.asSequence()
            .mapNotNull { r -> r.phoneE164?.let { existing[it] } }
            .distinct()
            .toList()
        val aggregatesReplaced = if (supersededClients.isEmpty()) {
            0
        } else {
            importedVisitRepository.deleteAggregates(masterId, supersededClients, AGGREGATE_LABEL_PREFIX)
        }

        for (r in parsed.rows) {
            if (options.isExcluded(r.rowNumber)) {
                excludedVisits++
                continue
            }
            val clientId = r.phoneE164?.let { existing[it] }
            val startsAt = r.lastVisitAt?.atStartOfDay(ZoneOffset.UTC)?.toInstant()
            if (clientId == null || startsAt == null) {
                skippedNoClient++
                continue
            }
            val service = visitServiceName(r)
            // Re-importing the same export must not double the history — and the check is in code,
            // not a UNIQUE constraint, because a violation would roll back the entire batch.
            if (!known.add(VisitKey(clientId, startsAt, service))) {
                skippedDuplicate++
                continue
            }
            importedVisitRepository.save(
                ImportedVisit(
                    masterId = masterId, clientId = clientId, serviceName = service,
                    startsAt = startsAt, priceKopecks = r.spendKopecks ?: 0,
                    source = parsed.format, importBatchId = batchId,
                ),
            )
            visitsCreated++
        }

        auditService.log(
            "CLIENT_VISITS_IMPORTED", masterUser.id, "IMPORT_BATCH", batchId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "masterId" to masterId.toString(), "visitsCreated" to visitsCreated.toString(),
                    "skippedDuplicate" to skippedDuplicate.toString(),
                    "skippedNoClient" to skippedNoClient.toString(),
                    "aggregatesReplaced" to aggregatesReplaced.toString(),
                    "consentConfirmed" to "true", "fileSha256" to sha256Hex(bytes),
                ),
            ),
        )
        batchRepositoryUpdateCount(batchId, visitsCreated)
        return ImportResultDto(
            batchId = batchId, created = 0, linked = 0, skippedExistingAccount = 0,
            skippedDuplicateInFile = skippedDuplicate, skippedEmpty = skippedNoClient,
            visitsCreated = visitsCreated, mode = ImportMode.VISITS,
            aggregatesReplaced = aggregatesReplaced, excluded = excludedVisits,
        )
    }

    /** Keep import_batch.created_count meaningful for VISITS batches too (it counts what was made). */
    private fun batchRepositoryUpdateCount(batchId: UUID, count: Int) {
        importBatchRepository.findById(batchId).ifPresent {
            it.createdCount = count
            importBatchRepository.save(it)
        }
    }

    /** A visit needs a label; an untitled row is still real history, so it gets a neutral one. */
    private fun visitServiceName(r: ParsedClientRow): String = r.serviceName ?: "Визит (импорт)"

    private fun existingVisitKeys(masterId: UUID, clientIds: Set<UUID>): Set<VisitKey> =
        if (clientIds.isEmpty()) {
            emptySet()
        } else {
            importedVisitRepository.findVisitKeys(masterId, clientIds)
                .map { VisitKey(it[0] as UUID, Instant.ofEpochMilli((it[1] as Number).toLong()), it[2] as String) }
                .toSet()
        }

    /**
     * Fuzzy name matches for the whole file in ONE query. Names are joined with a control character
     * the DB splits back apart — a per-row query would be an N+1 across the master's entire base.
     */
    private fun lookupSimilarNames(masterId: UUID, names: List<String>): Map<String, SimilarClient> {
        val distinct = names.mapNotNull { it.trim().lowercase().takeIf(String::isNotBlank) }
            .distinct()
            .take(MAX_FUZZY_NAMES)
        if (distinct.isEmpty()) return emptyMap()

        return importDedupRepository
            .findSimilarClientNames(
                masterId, distinct.joinToString(FUZZY_SEPARATOR), FUZZY_SEPARATOR, FUZZY_THRESHOLD, MAX_FUZZY_ROWS,
            )
            .groupBy { it[0] as String }
            .mapValues { (_, matches) ->
                // Best match wins — the master only needs the most convincing candidate.
                val best = matches.maxBy { (it[3] as Number).toDouble() }
                SimilarClient(clientId = best[1] as UUID, name = best[2] as String)
            }
    }

    private data class VisitKey(val clientId: UUID, val startsAt: Instant, val serviceName: String)

    private data class SimilarClient(val clientId: UUID, val name: String)

    /**
     * Name-only rows become STUB clients, and [StubClientFactory] enforces a per-master cap by
     * THROWING — which, inside the single commit transaction, would discard the entire import.
     *
     * This is the PREVIEW half: it tells the master before they spend time on the file. The commit
     * re-checks independently ([requireStubHeadroom]), because a warning can be ignored and the
     * headroom can be consumed between the two calls.
     */
    private fun buildWarnings(
        masterId: UUID,
        rows: List<ImportPreviewRowDto>,
        parsedRows: List<ParsedClientRow>,
    ): List<String> {
        val byRowNumber = parsedRows.associateBy { it.rowNumber }
        val newStubs = rows.count { r ->
            r.action == ImportRowAction.CREATE && byRowNumber[r.rowNumber]?.phoneE164 == null
        }
        if (newStubs == 0) return emptyList()

        val cap = stubContactProperties.maxActiveStubsPerMaster
        val active = userRepository
            .countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB)
        val room = (cap - active).coerceAtLeast(0)
        if (newStubs <= room) return emptyList()

        return listOf(
            "В файле $newStubs клиентов без телефона, а добавить можно ещё $room (лимит $cap). " +
                "Импорт не будет выполнен — укажите телефоны или импортируйте файл частями.",
        )
    }

    /**
     * Refuse a commit that cannot fit, BEFORE writing anything. Counts only the rows that will
     * actually become stubs — excluded rows and rows with a phone are not stubs.
     */
    private fun requireStubHeadroom(masterId: UUID, rows: List<ParsedClientRow>, options: ImportOptions) {
        if (options.mode == ImportMode.VISITS) return // this mode creates no clients at all

        val newStubs = rows.count { r ->
            !options.isExcluded(r.rowNumber) && r.usable && r.phoneE164 == null
        }
        if (newStubs == 0) return

        val cap = stubContactProperties.maxActiveStubsPerMaster
        val active = userRepository
            .countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB)
        val room = (cap - active).coerceAtLeast(0)
        if (newStubs <= room) return

        throw BusinessRuleException(
            "В файле $newStubs клиентов без телефона, а добавить можно ещё $room (лимит $cap). " +
                "Снимите лишние строки, укажите телефоны или импортируйте частями.",
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun resolveMasterId(masterUser: User): UUID {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        return requireNotNull(master.id)
    }

    private fun lookupExistingByPhone(masterId: UUID, phones: Set<String>): Map<String, UUID> =
        if (phones.isEmpty()) {
            emptyMap()
        } else {
            importDedupRepository.findExistingClientPhones(masterId, phones)
                .associate { (it[0] as String) to (it[1] as UUID) }
        }

    /**
     * Attach the imported note/birthday + the aggregate visit-history to a JUST-created client. The
     * client was created by THIS master (created_by) so the relaxed upsertNote gate passes. Aggregate
     * history (one row per client: last-visit / total-spent / count) becomes a single labelled
     * imported_visit so last-visit + spend surface in the CRM (visit-count goes into the label, since
     * the aggregate can't be exploded into individual dated visits).
     */
    private fun attachHistory(masterUser: User, clientId: UUID, r: ParsedClientRow, masterId: UUID, batchId: UUID, source: ImportSource) {
        if (r.note != null || r.birthday != null) {
            clientNoteService.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = r.note, birthday = r.birthday))
        }
        if (r.lastVisitAt != null || r.spendKopecks != null) {
            val label = if (r.visitCount != null) {
                "$AGGREGATE_LABEL_PREFIX (${r.visitCount} визитов)"
            } else {
                AGGREGATE_LABEL_PREFIX
            }
            importedVisitRepository.save(
                ImportedVisit(
                    masterId = masterId, clientId = clientId, serviceName = label,
                    startsAt = r.lastVisitAt?.atStartOfDay(ZoneOffset.UTC)?.toInstant() ?: Instant.now(),
                    priceKopecks = r.spendKopecks ?: 0, source = source, importBatchId = batchId,
                ),
            )
        }
    }

    /**
     * T1.2 — one-shot revert: delete the clients an import batch created that are still UNTOUCHED
     * since the import. A single FK-safe DELETE skips any client that has a row in ANY client_id table
     * (booking / note / manual visit / recurring / waitlist / review / … — the authoritative
     * [com.qleex.clientnotes.ClientMergeService] list), a verified login (the real owner claimed the
     * phone), or a merge tombstone — deleting those would destroy real data or hit an FK RESTRICT.
     * Idempotent: a second revert is a no-op. Master-scoped (own batch only).
     */
    @Transactional
    fun revertBatch(masterUser: User, batchId: UUID): ImportRevertResultDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")
        val masterId = resolveMasterId(masterUser)
        val batch = importBatchRepository.findByIdAndMasterId(batchId, masterId)
            ?: throw NotFoundException("Импорт не найден")
        if (batch.revertedAt != null) {
            return ImportRevertResultDto(batchId, deleted = 0, skipped = userRepository.countByImportBatchId(batchId).toInt(), alreadyReverted = true)
        }

        // A VISITS batch creates no clients, so the client DELETE below would report 0 and leave the
        // imported history in place — a revert that reverts nothing.
        //
        // A CLIENTS batch is the opposite case: deleting its visits here would ALSO strip the history
        // of survivors — clients kept precisely because the master has used them since the import.
        // Their rows are removed by the FK cascade if and only if the client itself is deleted.
        val deletedVisits = if (batch.mode == ImportMode.VISITS) {
            em.createNativeQuery("DELETE FROM imported_visit WHERE import_batch_id = :batchId")
                .setParameter("batchId", batchId)
                .executeUpdate()
        } else {
            0
        }
        val deleted = em.createNativeQuery(REVERT_DELETE_SQL).setParameter("batchId", batchId).executeUpdate()
        // Survivors (still tagged with this batch) are the clients kept because of post-import activity.
        val skipped = userRepository.countByImportBatchId(batchId).toInt()

        batch.revertedAt = Instant.now()
        importBatchRepository.save(batch)
        auditService.log(
            "CLIENT_BASE_IMPORT_REVERTED", masterUser.id, "IMPORT_BATCH", batchId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "masterId" to masterId.toString(), "deleted" to deleted.toString(),
                    "skipped" to skipped.toString(), "visitsDeleted" to deletedVisits.toString(),
                ),
            ),
        )
        return ImportRevertResultDto(batchId, deleted, skipped, alreadyReverted = false, visitsDeleted = deletedVisits)
    }

    private companion object {
        // Above this the two names are the same person often enough to be worth showing; below it the
        // preview would cry wolf on every short RU first name.
        const val FUZZY_THRESHOLD = 0.45
        const val FUZZY_SEPARATOR = "\u0001" // never occurs in a name
        const val MAX_FUZZY_NAMES = 2_000
        const val MAX_FUZZY_ROWS = 10_000
        /** Prefix of the synthetic aggregate row a CLIENTS import writes; see attachHistory. */
        const val AGGREGATE_LABEL_PREFIX = "Импортированная история"


        // Delete import-created clients UNTOUCHED since the import. Every client_id table is guarded
        // (NOT EXISTS) so the DELETE never violates a RESTRICT/NO-ACTION FK (bookings, client_packages,
        // …) and never cascade-removes real post-import data (notes, manual visits, …); a verified
        // login or a merge tombstone also keeps the row. The only thing that cascades on delete is the
        // unverified PHONE identity the import created (user_auth_identities ON DELETE CASCADE).
        const val REVERT_DELETE_SQL = """
            DELETE FROM users u
            WHERE u.import_batch_id = :batchId
              AND u.merged_into_user_id IS NULL
              AND NOT EXISTS (SELECT 1 FROM bookings t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM booking_intents t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM booking_chat_threads t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM client_notes t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM client_packages t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM client_tag_assignments t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM imported_visit t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM recurring_bookings t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM retention_reminders t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM reviews t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM visit_photos t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM waitlist_entries t WHERE t.client_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM user_auth_identities i WHERE i.user_id = u.id AND i.verified = true)
        """
    }
}
