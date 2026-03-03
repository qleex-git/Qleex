package com.qleex.payments.enums

enum class PaymentStatus {
    CREATING,   // saved before provider call; retry scheduler cleans up stale entries
    PENDING,
    AUTHORIZED,
    CAPTURED,
    REFUNDED,
    FAILED,
    CANCELED,
}
