package com.qleex.admin.audit

/**
 * The entity a metadata reference (or the event's own entity) points at, plus the
 * Russian label shown to the operator. Resolution (id -> display name) is done at
 * READ time in [AuditEventEnricher]; the immutable, hash-chained audit_events row is
 * never rewritten. CLIENT and USER both resolve via the users table — the distinction
 * is only the label (a booking client vs. a generic actor such as an approver).
 */
enum class AuditRefType(val label: String) {
    CLIENT("Клиент"),
    USER("Пользователь"),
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
 * @param refs Metadata keys that hold a UUID pointing at a resolvable entity. Merged with
 *   [AuditEventDescriptors.KNOWN_REF_KEYS] at read time, so a descriptor only needs to
 *   declare a ref when its title template references it.
 */
data class AuditEventDescriptor(
    val titleTemplate: String,
    val refs: Map<String, AuditRefType> = emptyMap(),
)

/**
 * Registry of humanisation descriptors keyed by audit `action`, plus the global
 * [KNOWN_REF_KEYS] convention. Intentionally a plain code map (not persisted) so it stays
 * consistent with the hash-chained history and can grow one action at a time. Actions
 * without a descriptor still get their references resolved via the convention; they just
 * fall back to the frontend's mechanical label instead of a hand-written sentence.
 */
object AuditEventDescriptors {

    /**
     * Metadata keys that, by naming convention, hold a UUID for a resolvable entity —
     * applied to EVERY event so reference resolution scales without a per-action
     * descriptor. Descriptor-declared [AuditEventDescriptor.refs] win on conflict.
     */
    val KNOWN_REF_KEYS: Map<String, AuditRefType> = mapOf(
        "clientId" to AuditRefType.CLIENT,
        "survivorId" to AuditRefType.CLIENT,
        "serviceId" to AuditRefType.SERVICE,
        "masterId" to AuditRefType.MASTER,
        "bookingId" to AuditRefType.BOOKING,
        "oldBookingId" to AuditRefType.BOOKING,
        "newBookingId" to AuditRefType.BOOKING,
        "createdBy" to AuditRefType.USER,
        "approvedBy" to AuditRefType.USER,
        "rejectedBy" to AuditRefType.USER,
        "clearedPriorApprovedBy" to AuditRefType.USER,
        "assignedTo" to AuditRefType.USER,
        "previousAssignee" to AuditRefType.USER,
        "recipientUserId" to AuditRefType.USER,
    )

    /**
     * entityType string -> ref type for resolving the event's OWN entity. Only maps
     * types whose entityId is reliably that entity's id; non-uuid entityIds (e.g. "list")
     * are filtered out at resolution time.
     */
    val ENTITY_REF_TYPES: Map<String, AuditRefType> = mapOf(
        "BOOKING" to AuditRefType.BOOKING,
        "User" to AuditRefType.USER,
        "USER" to AuditRefType.USER,
        "MASTER_PROFILE" to AuditRefType.MASTER,
        "MasterProfile" to AuditRefType.MASTER,
    )

    val REGISTRY: Map<String, AuditEventDescriptor> = mapOf(
        // ── Bookings ──────────────────────────────────────────────────────────
        "BOOKING_WALK_IN_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor} — живая запись: клиент {clientId}, услуга «{serviceId}», {startsAt}",
            refs = mapOf("clientId" to AuditRefType.CLIENT, "serviceId" to AuditRefType.SERVICE),
        ),
        "BOOKING_RESCHEDULED" to AuditEventDescriptor(
            titleTemplate = "{actor} перенёс запись: {oldStartsAt} → {newStartsAt}",
        ),
        "BOOKING_MOVED" to AuditEventDescriptor(
            titleTemplate = "{actor} перенёс запись: {oldStartsAt} → {newStartsAt}",
        ),
        "ADMIN_CANCEL_BOOKING" to AuditEventDescriptor(titleTemplate = "{actor} отменил бронь: {oldStatus} → {newStatus}"),
        "ADMIN_CONFIRM_BOOKING" to AuditEventDescriptor(titleTemplate = "{actor} подтвердил бронь: {oldStatus} → {newStatus}"),
        "ADMIN_COMPLETE_BOOKING" to AuditEventDescriptor(titleTemplate = "{actor} завершил бронь: {oldStatus} → {newStatus}"),
        "ADMIN_NO_SHOW_BOOKING" to AuditEventDescriptor(titleTemplate = "{actor} отметил неявку: {oldStatus} → {newStatus}"),
        "CLIENT_ARRIVED" to AuditEventDescriptor(titleTemplate = "{actor}: клиент пришёл на приём"),
        "AUTO_COMPLETED" to AuditEventDescriptor(titleTemplate = "Авто-завершение брони"),
        "TIP_CREATED" to AuditEventDescriptor(titleTemplate = "{actor}: чаевые {amountKopecks}"),
        "PROMO_CODE_APPLIED" to AuditEventDescriptor(titleTemplate = "{actor}: промокод {code} — скидка {discountKopecks}"),

        // ── Реферальная программа ─────────────────────────────────────────────
        // `clientId` / `bookingId` резолвятся конвенцией (KNOWN_REF_KEYS); отдельный
        // `referrerUserId` объявлен явно, потому что шаблон на него ссылается.
        "REFERRAL_ATTRIBUTED" to AuditEventDescriptor(
            titleTemplate = "{actor} применил реферальный код {code} — пригласил {referrerUserId}",
            refs = mapOf("referrerUserId" to AuditRefType.USER),
        ),
        "REFERRAL_QUALIFIED" to AuditEventDescriptor(
            titleTemplate = "Реферал квалифицирован: клиент {clientId} завершил первую запись",
        ),
        "REFERRAL_REWARDED" to AuditEventDescriptor(
            titleTemplate = "{actor} получил награду за реферала: промокод {code} ({discountPercent}%) до {validUntil}",
        ),
        "RECURRING_BOOKING_CREATED" to AuditEventDescriptor(titleTemplate = "{actor}: создана повторяющаяся запись"),

        // ── Client base ───────────────────────────────────────────────────────
        "CLIENT_PAST_VISIT_ADDED" to AuditEventDescriptor(
            titleTemplate = "{actor}: добавлен прошлый визит — клиент {clientId}",
            refs = mapOf("clientId" to AuditRefType.CLIENT),
        ),
        "PACKAGE_ISSUED" to AuditEventDescriptor(
            titleTemplate = "{actor}: выдан пакет — клиент {clientId}, сеансов {sessions}",
            refs = mapOf("clientId" to AuditRefType.CLIENT),
        ),
        "CLIENT_MERGED" to AuditEventDescriptor(
            titleTemplate = "{actor}: объединение клиентов → {survivorId}",
            refs = mapOf("survivorId" to AuditRefType.CLIENT),
        ),
        "CLIENT_BASE_IMPORTED" to AuditEventDescriptor(titleTemplate = "{actor}: импорт клиентской базы — создано {created}, привязано {linked}"),
        "CLIENT_VISITS_IMPORTED" to AuditEventDescriptor(titleTemplate = "{actor}: импорт визитов — создано {visitsCreated}"),
        "CLIENT_STUB_PROMOTED" to AuditEventDescriptor(titleTemplate = "{actor}: клиент подтвердил аккаунт"),
        "CLIENT_BLOCKED" to AuditEventDescriptor(
            titleTemplate = "{actor}: клиент {clientId} заблокирован от онлайн-записи",
            refs = mapOf("clientId" to AuditRefType.CLIENT),
        ),
        "CLIENT_UNBLOCKED" to AuditEventDescriptor(
            titleTemplate = "{actor}: клиент {clientId} разблокирован",
            refs = mapOf("clientId" to AuditRefType.CLIENT),
        ),

        // ── Документы мастера (сертификаты/дипломы) ───────────────────────────
        "CREDENTIAL_ADDED" to AuditEventDescriptor(titleTemplate = "{actor}: добавлен документ «{title}» ({kind})"),
        "CREDENTIAL_UPDATED" to AuditEventDescriptor(titleTemplate = "{actor}: изменён документ «{title}» ({kind})"),
        "CREDENTIAL_DELETED" to AuditEventDescriptor(titleTemplate = "{actor}: удалён документ «{title}» ({kind})"),

        // ── Payments / payouts ────────────────────────────────────────────────
        "PAYOUT_CREATED" to AuditEventDescriptor(
            titleTemplate = "{actor}: выплата {netKopecks} — мастер {masterId}",
            refs = mapOf("masterId" to AuditRefType.MASTER),
        ),
        "PAYOUT_SETTINGS_VERIFIED" to AuditEventDescriptor(titleTemplate = "{actor}: реквизиты выплат подтверждены — мастер {masterId}"),
        "PAYOUT_SETTINGS_REJECTED" to AuditEventDescriptor(titleTemplate = "{actor}: реквизиты выплат отклонены — {reason}"),
        "PAYMENT_CAPTURED" to AuditEventDescriptor(titleTemplate = "Платёж списан"),
        "PAYMENT_VOIDED" to AuditEventDescriptor(titleTemplate = "Платёж отменён"),
        "CARD_SET_DEFAULT" to AuditEventDescriptor(titleTemplate = "{actor}: карта по умолчанию ({cardType} •{last4})"),

        // ── Auth / staff ──────────────────────────────────────────────────────
        "OTP_REQUESTED" to AuditEventDescriptor(titleTemplate = "{actor}: запрос кода ({type})"),
        "OTP_VERIFIED" to AuditEventDescriptor(titleTemplate = "{actor}: код подтверждён ({type})"),
        "OTP_VERIFY_FAILED" to AuditEventDescriptor(titleTemplate = "{actor}: неверный код ({type})"),
        "STAFF_LOGIN" to AuditEventDescriptor(titleTemplate = "{actor}: вход сотрудника ({role})"),
        "STAFF_LOGIN_FAILED" to AuditEventDescriptor(titleTemplate = "{actor}: неудачный вход сотрудника — {reason}"),
        "STAFF_LOGIN_RISK" to AuditEventDescriptor(titleTemplate = "{actor}: рискованный вход — {fromGeoname} → {toGeoname}"),

        // ── Admin moderation / governance ─────────────────────────────────────
        "APPROVE_MASTER_PROFILE" to AuditEventDescriptor(titleTemplate = "{actor}: профиль мастера одобрен"),
        "REJECT_MASTER_PROFILE" to AuditEventDescriptor(titleTemplate = "{actor}: профиль мастера отклонён"),
        "BLOCK_MASTER_PROFILE" to AuditEventDescriptor(titleTemplate = "{actor}: профиль мастера заблокирован"),
        "CHANGE_USER_ROLE" to AuditEventDescriptor(titleTemplate = "{actor}: смена роли пользователя: {oldValue} → {newValue}"),
        "CHANGE_USER_STATUS" to AuditEventDescriptor(titleTemplate = "{actor}: смена статуса пользователя: {oldValue} → {newValue}"),
        "SET_SERVICE_CATEGORY" to AuditEventDescriptor(titleTemplate = "{actor}: категория услуги «{serviceName}» → {newCategory}"),

        // ── Email / campaigns ─────────────────────────────────────────────────
        "EMAIL_CAMPAIGN_CREATED" to AuditEventDescriptor(titleTemplate = "{actor}: создана кампания «{title}»"),
        "EMAIL_CAMPAIGN_SCHEDULED" to AuditEventDescriptor(titleTemplate = "{actor}: кампания запланирована на {scheduledAt} ({audienceSize} получателей)"),
        "EMAIL_CAMPAIGN_REVIEW_APPROVED" to AuditEventDescriptor(titleTemplate = "{actor}: кампания одобрена к отправке"),
        "EMAIL_AD_HOC_SENT" to AuditEventDescriptor(titleTemplate = "{actor}: разовое письмо отправлено ({status})"),

        // ── Reviews / support ─────────────────────────────────────────────────
        "REVIEW_MODERATED" to AuditEventDescriptor(titleTemplate = "{actor}: отзыв промодерирован ({status})"),
        "TICKET_CREATED" to AuditEventDescriptor(titleTemplate = "{actor}: создан тикет ({category})"),
        "TICKET_ASSIGNED" to AuditEventDescriptor(titleTemplate = "{actor}: тикет назначен"),
        "TICKET_STATUS_CHANGED" to AuditEventDescriptor(titleTemplate = "{actor}: статус тикета: {oldStatus} → {newStatus}"),

        // ── Account / legal ───────────────────────────────────────────────────
        "LEGAL_ACCEPTED" to AuditEventDescriptor(titleTemplate = "{actor}: принят документ {type} v{version}"),
        "LEGAL_WITHDRAWN" to AuditEventDescriptor(titleTemplate = "{actor}: отозвано согласие {type} v{version}"),
        "ACCOUNT_DELETION_REQUESTED" to AuditEventDescriptor(titleTemplate = "{actor}: запрос на удаление аккаунта"),
        "ACCOUNT_DELETION_FINALIZED" to AuditEventDescriptor(titleTemplate = "Аккаунт удалён"),
        "DATA_EXPORT_COMPLETED" to AuditEventDescriptor(titleTemplate = "{actor}: выгрузка данных ({sizeBytes} байт)"),
    )

    fun forAction(action: String): AuditEventDescriptor? = REGISTRY[action]
}
