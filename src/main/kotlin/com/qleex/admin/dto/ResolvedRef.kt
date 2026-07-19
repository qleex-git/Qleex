package com.qleex.admin.dto

/**
 * A UUID reference inside an audit event that has been resolved to a human display name
 * at read time — WITHOUT dropping the raw id. Operators read [name]; they keep [id] for
 * DB lookups and pivot links. [name] is null when the referenced entity can't be found
 * (deleted, etc.), in which case the UI shows the id alone.
 */
data class ResolvedRef(
    /** Metadata key holding the id, or "entity" for the event's own entityType/entityId. */
    val key: String,
    /** [com.qleex.admin.audit.AuditRefType] name: CLIENT / SERVICE / MASTER / BOOKING. */
    val type: String,
    /** Russian label for the operator, e.g. "Клиент". */
    val label: String,
    /** Raw id — always preserved so the operator can search the DB / pivot. */
    val id: String,
    /** Resolved display name, or null when the entity could not be resolved. */
    val name: String?,
)
