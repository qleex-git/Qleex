package com.qleex.promo.enums

enum class PromoValidationFailure {
    NOT_FOUND,
    DISABLED,
    EXPIRED,
    NOT_ACTIVE_YET,
    MIN_ORDER_NOT_MET,
    MAX_USES_REACHED,
    ALREADY_USED,
    FULL_CARD_REQUIRED,
    SELF_USE_NOT_ALLOWED,
}
