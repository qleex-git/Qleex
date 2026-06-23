package com.qleex.calendarsync.enums

/** The external calendar system a master connects (T2.2). Drives the default [PiiLocality]. */
enum class CalendarProvider {
    /** Yandex 360 — RU-resident infrastructure → may receive client PII on push. */
    YANDEX_360,

    /** Apple iCloud CalDAV — foreign → opaque «Занято» blocks only. */
    APPLE_ICLOUD,

    /** Google Calendar — foreign → opaque «Занято» blocks only. */
    GOOGLE,

    /** Any other CalDAV server (self-hosted, etc.). Treated as FOREIGN by default (conservative). */
    GENERIC_CALDAV,
}

/**
 * 152-ФЗ data-locality classification of an external calendar. Client personal data (name, phone) may
 * leave Qleex only to a RU-resident calendar; everything else gets opaque busy blocks with no PII.
 */
enum class PiiLocality {
    RU_RESIDENT,
    FOREIGN,
}

/** Which way a connected calendar syncs. */
enum class SyncDirection {
    /** External busy → Qleex time blocks (read external availability). */
    PULL,

    /** Qleex bookings → external events (publish to the master's other calendar). */
    PUSH,

    /** Both directions. */
    BOTH,
}

/** Lifecycle of a [com.qleex.calendarsync.entity.CalendarSyncAccount]. */
enum class SyncAccountStatus {
    ACTIVE,

    /** Last sync failed (auth/network); paused until re-checked. */
    ERROR,

    /** Master-disabled; retained for re-enable without re-entering credentials. */
    DISABLED,
}
