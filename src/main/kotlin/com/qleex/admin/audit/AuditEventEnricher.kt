package com.qleex.admin.audit

import com.qleex.admin.dto.AuditEventDto
import com.qleex.admin.dto.ResolvedRef
import com.qleex.audit.AuditEvent
import com.qleex.bookings.BookingNumberFormatter
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Read-time humanisation of a page of audit events. Mirrors the existing
 * [com.qleex.admin.AdminAuditQueryService.resolveActors] pattern: gather every referenced
 * id across the whole page, batch-resolve names per entity type in ONE query each (no
 * N+1), then attach a human [AuditEventDto.title] and [AuditEventDto.resolvedRefs].
 *
 * The audit row itself is never mutated — names are resolved on read so the immutable,
 * hash-chained history stays intact while operators still see current names.
 */
@Service
class AuditEventEnricher(
    private val userRepository: UserRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * @param actorsById actors already resolved by the caller (reused for the actor name).
     */
    fun enrich(events: List<AuditEvent>, actorsById: Map<UUID, User>): List<AuditEventDto> {
        if (events.isEmpty()) return emptyList()

        val metadataByIndex = events.map { parseMetadata(it.metadata) }

        // 1. Collect referenced ids grouped by target entity type.
        val idsByType = HashMap<AuditRefType, MutableSet<UUID>>()
        events.forEachIndexed { i, event ->
            val metadata = metadataByIndex[i]
            AuditEventDescriptors.forAction(event.action)?.refs?.forEach { (key, type) ->
                toUuid(metadata[key])?.let { idsByType.getOrPut(type) { HashSet() }.add(it) }
            }
            entityRefType(event.entityType)?.let { type ->
                toUuid(event.entityId)?.let { idsByType.getOrPut(type) { HashSet() }.add(it) }
            }
        }

        // 2. Batch-resolve names, one query per entity type.
        val namesByType = resolveNames(idsByType)

        // 3. Build the enriched DTO per event.
        return events.mapIndexed { i, event ->
            val actor = event.actorId?.let(actorsById::get)
            val metadata = metadataByIndex[i]
            val descriptor = AuditEventDescriptors.forAction(event.action)

            val resolvedRefs = buildResolvedRefs(event, metadata, descriptor, namesByType)
            val title = descriptor?.let {
                val refNames = it.refs.mapValues { (key, type) -> nameOf(namesByType, type, metadata[key]) }
                AuditTitleRenderer.render(it.titleTemplate, actor?.name, metadata, refNames)
            }

            AuditEventDto.from(event, actor).copy(
                title = title,
                resolvedRefs = resolvedRefs.ifEmpty { null },
            )
        }
    }

    private fun buildResolvedRefs(
        event: AuditEvent,
        metadata: Map<String, Any?>,
        descriptor: AuditEventDescriptor?,
        namesByType: Map<AuditRefType, Map<UUID, String?>>,
    ): List<ResolvedRef> {
        val refs = mutableListOf<ResolvedRef>()
        descriptor?.refs?.forEach { (key, type) ->
            val rawId = metadata[key]?.toString() ?: return@forEach
            refs += ResolvedRef(key, type.name, type.label, rawId, nameOf(namesByType, type, rawId))
        }
        // The event's own entity (only BOOKING today — a clear, self-describing target).
        val entityType = entityRefType(event.entityType)
        val entityId = event.entityId
        if (entityType != null && entityId != null && refs.none { it.id == entityId }) {
            refs += ResolvedRef("entity", entityType.name, entityType.label, entityId, nameOf(namesByType, entityType, entityId))
        }
        return refs
    }

    private fun resolveNames(idsByType: Map<AuditRefType, Set<UUID>>): Map<AuditRefType, Map<UUID, String?>> {
        val result = HashMap<AuditRefType, Map<UUID, String?>>()
        idsByType[AuditRefType.CLIENT]?.takeIf { it.isNotEmpty() }?.let { ids ->
            result[AuditRefType.CLIENT] = userRepository.findAllById(ids).associate { it.id!! to it.name }
        }
        idsByType[AuditRefType.SERVICE]?.takeIf { it.isNotEmpty() }?.let { ids ->
            result[AuditRefType.SERVICE] = masterServiceRepository.findAllById(ids).associate { it.id!! to it.name }
        }
        idsByType[AuditRefType.MASTER]?.takeIf { it.isNotEmpty() }?.let { ids ->
            result[AuditRefType.MASTER] = masterProfileRepository.findAllById(ids).associate { it.id!! to it.displayName }
        }
        idsByType[AuditRefType.BOOKING]?.takeIf { it.isNotEmpty() }?.let { ids ->
            result[AuditRefType.BOOKING] =
                bookingRepository.findAllById(ids).associate { it.id!! to BookingNumberFormatter.format(it.bookingNumber) }
        }
        return result
    }

    private fun nameOf(namesByType: Map<AuditRefType, Map<UUID, String?>>, type: AuditRefType, rawId: Any?): String? =
        toUuid(rawId)?.let { namesByType[type]?.get(it) }

    private fun entityRefType(entityType: String?): AuditRefType? =
        if (entityType == "BOOKING") AuditRefType.BOOKING else null

    @Suppress("UNCHECKED_CAST")
    private fun parseMetadata(json: String?): Map<String, Any?> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching { objectMapper.readValue(json, Map::class.java) as Map<String, Any?> }
            .getOrElse {
                log.debug("Unparseable audit metadata, skipping enrichment for this row")
                emptyMap()
            }
    }

    private fun toUuid(raw: Any?): UUID? =
        raw?.let { runCatching { UUID.fromString(it.toString()) }.getOrNull() }
}
