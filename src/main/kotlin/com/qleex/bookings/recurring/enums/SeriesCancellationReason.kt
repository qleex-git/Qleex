package com.qleex.bookings.recurring.enums

enum class SeriesCancellationReason {
    CLIENT_REQUEST,
    MASTER_REQUEST,
    MASTER_INACTIVE,
    SERVICE_INACTIVE,
    NO_SHOW_POLICY,
    NATURAL_EXPIRY,
    UNGENERATABLE,
    SCHEDULE_CHANGED,
}
