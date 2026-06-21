package com.qleex.users.enums

/**
 * Discriminates a fully-registered user from a master-created STUB — an off-platform client a
 * master logged in their book/CRM (no auth identity, so it can't sign in). T1.1.
 *
 * A STUB is *promotable*: adding a phone gives it a real `UserAuthIdentity(PHONE)` and flips it to
 * REGISTERED, or it is merged into an existing user. Stubs are excluded from analytics/admin
 * counters and from the token-issuance paths. Stored as TEXT + CHECK (see V43); existing phone
 * stubs (which DO have a PHONE identity) keep the REGISTERED default.
 */
enum class ContactKind {
    REGISTERED,
    STUB,
}
