package com.qleex.salons.enums

/**
 * Kind of a bookable salon resource. Stored as TEXT with a CHECK
 * (`salon_resources_kind_check`, V87), consistent with every other enum-as-TEXT
 * in the schema.
 */
enum class SalonResourceKind {
    /** A room / cabinet / chair. */
    ROOM,

    /** A machine or apparatus (laser, solarium, …). */
    EQUIPMENT,
}
