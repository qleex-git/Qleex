package com.qleex.bookings.enums

enum class RescheduleBlockedReason {
    BOOKING_NOT_ACTIVE,
    PAST_START_TIME,
    MASTER_INACTIVE,
    SERVICE_INACTIVE,
    TOO_SOON,
    MAX_RESCHEDULES,
}
