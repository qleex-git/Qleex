package com.qleex.masters.enums

/**
 * Kind of trust document a master publishes on the public profile.
 *
 * Stored as TEXT with a CHECK constraint (V89) — mirrors the enum-as-TEXT
 * convention (`@Enumerated(EnumType.STRING)`). `CERTIFICATE` is the entity
 * default (the most common case). `OTHER` is the escape hatch so the set
 * never blocks a legitimate document that doesn't fit the taxonomy.
 */
enum class MasterCredentialKind {
    DIPLOMA,
    CERTIFICATE,
    LICENSE,
    AWARD,
    OTHER,
}
