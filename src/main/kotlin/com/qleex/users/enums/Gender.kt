package com.qleex.users.enums

/**
 * Self-declared gender for service personalization (master-recommendation by
 * gender preference, demographic analytics with consent). NOT a regulatory
 * input — РФ legislation does not require gender capture for marketplace
 * services.
 *
 * `NOT_SPECIFIED` is the default and the privacy-respecting choice; users
 * opt into MALE / FEMALE explicitly via signup `DemographicsStep` or
 * `/settings/profile` later. Editable any time post-registration; no
 * auditable consequences when changed.
 */
enum class Gender {
    NOT_SPECIFIED,
    MALE,
    FEMALE,
}
