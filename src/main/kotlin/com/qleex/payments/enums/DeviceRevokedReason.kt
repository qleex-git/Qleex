package com.qleex.payments.enums

enum class DeviceRevokedReason {
    EXPIRED,
    USER_REQUEST,
    ACCOUNT_DELETION,
    FINGERPRINT_DRIFT,
    CONSECUTIVE_FAILURES,
    ADMIN_ACTION,
}
