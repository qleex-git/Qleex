package com.qleex.admin.audit

/**
 * The entity a metadata reference (or the event's own entity) points at, plus the
 * Russian label shown to the operator. Resolution (id -> display name) is done at
 * READ time in [AuditEventEnricher]; the immutable, hash-chained audit_events row is
 * never rewritten.
 */
enum class AuditRefType(val label: String) {
    CLIENT("Клиент"),
    SERVICE("Услуга"),
    MASTER("Мастер"),
    BOOKING("Бронь"),
}

/**
 * Presentation descriptor for one audit action. Purely additive metadata used to
 * humanise an event for operators — it never changes what is stored.
 *
 * @param titleTemplate A Russian sentence with `{placeholder}` slots. Supported slots:
 *   - `{actor}`             -> resolved actor name (falls back to "Система")
 *   - `{<refKey>}`          -> resolved entity name for a key declared in [refs]
 *                             (falls back to a short id so the operator can still search)
 *   - `{<metadataKey>}`     -> the raw metadata value, with ISO datetimes localised to
 *                             Moscow time and `*Kopecks` values rendered as rubles
 * @param refs Metadata keys that hold a UUID pointing at a resolvable entity.
 */
data class AuditEventDescriptor(
    val titleTemplate: String,
    val refs: Map<String, AuditRefType> = emptyMap(),
)

/**
 * Registry of humanisation descriptors keyed by audit `action`. Intentionally a plain
 * code map (not persisted) so it stays consistent with the hash-chained history and can
 * grow one action at a time. P1 covers the highest-volume booking / client-base / payout
 * events; actions without a descriptor fall back to the frontend's mechanical label.
 */
object AuditEventDescriptors {

    val REGISTRY: Map<String, AuditEventDescriptor> = mapOf(
        // ── Bookings ──────────────────────────────────────────────────────────
        "BOOKING_WALK_IN_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor} — живая запись: клиент {clientId}, услуга «{serviceId}», {startsAt}",
            refs = mapOf("clientId" to AuditRefType.CLIENT, "serviceId" to AuditRefType.SERVICE),
        ),
        "BOOKING_RESCHEDULED" to AuditEventDescriptor(
            titleTemplate = "{actor} перенёс запись: {oldStartsAt} → {newStartsAt}",
            refs = mapOf("oldBookingId" to AuditRefType.BOOKING),
        ),
        "BOOKING_MOVED" to AuditEventDescriptor(
            titleTemplate = "{actor} перенёс запись: {oldStartsAt} → {newStartsAt}",
        ),
        "ADMIN_CANCEL_BOOKING" to AuditEventDescriptor(
            titleTemplate = "{actor} отменил бронь: {oldStatus} → {newStatus}",
        ),
        "ADMIN_CONFIRM_BOOKING" to AuditEventDescriptor(
            titleTemplate = "{actor} подтвердил бронь: {oldStatus} → {newStatus}",
        ),
        "ADMIN_COMPLETE_BOOKING" to AuditEventDescriptor(
            titleTemplate = "{actor} завершил бронь: {oldStatus} → {newStatus}",
        ),
        "ADMIN_NO_SHOW_BOOKING" to AuditEventDescriptor(
            titleTemplate = "{actor} отметил неявку: {oldStatus} → {newStatus}",
        ),
        "CLIENT_ARRIVED" to AuditEventDescriptor(
            titleTemplate = "{actor}: клиент пришёл на приём",
        ),
        "AUTO_COMPLETED" to AuditEventDescriptor(
            titleTemplate = "Авто-завершение брони",
        ),
        "TIP_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor}: чаевые {amountKopecks}",
        ),
        "PROMO_CODE_APPLIED" to AuditEventDescriptor(
            titleTemplate = "{actor}: промокод {code} — скидка {discountKopecks}",
            refs = mapOf("bookingId" to AuditRefType.BOOKING),
        ),
        "RECURRING_BOOKING_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor}: создана повторяющаяся запись",
        ),

        // ── Client base ───────────────────────────────────────────────────────
        "CLIENT_PAST_VISIT_ADDED" to AuditEventDescriptor(
            titleTemplate = "{actor}: добавлен прошлый визит — клиент {clientId}",
            refs = mapOf("clientId" to AuditRefType.CLIENT, "masterId" to AuditRefType.MASTER),
        ),
        "PACKAGE_ISSUED" to AuditEventDescriptor(
            titleTemplate = "{actor}: выдан пакет — клиент {clientId}, сеансов {sessions}",
            refs = mapOf("clientId" to AuditRefType.CLIENT),
        ),
        "CLIENT_MERGED" to AuditEventDescriptor(
            titleTemplate = "{actor}: объединение клиентов → {survivorId}",
            refs = mapOf("survivorId" to AuditRefType.CLIENT, "masterId" to AuditRefType.MASTER),
        ),
        "CLIENT_BASE_IMPORTED" to AuditEventDescriptor(
            titleTemplate = "{actor}: импорт клиентской базы — создано {created}, привязано {linked}",
            refs = mapOf("masterId" to AuditRefType.MASTER),
        ),
        "CLIENT_STUB_PROMOTED" to AuditEventDescriptor(
            titleTemplate = "{actor}: клиент подтвердил аккаунт",
            refs = mapOf("masterId" to AuditRefType.MASTER),
        ),

        // ── Payouts ───────────────────────────────────────────────────────────
        "PAYOUT_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor}: выплата {netKopecks} — мастер {masterId}",
            refs = mapOf("masterId" to AuditRefType.MASTER),
        ),
    )

    fun forAction(action: String): AuditEventDescriptor? = REGISTRY[action]
}
