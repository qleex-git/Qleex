package com.qleex.retention.enums

enum class EligibilityResult {
    ELIGIBLE,
    NOT_OVERDUE,
    COOLDOWN_ACTIVE,
    OPTED_OUT,
    HAS_FUTURE_BOOKING,
    MASTER_INACTIVE,
    CLIENT_INACTIVE,
    DAILY_CAP_REACHED,
    OUTSIDE_QUIET_HOURS,
    INSUFFICIENT_HISTORY,
}
