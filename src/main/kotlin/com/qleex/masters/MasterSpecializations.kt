package com.qleex.masters

import com.qleex.masters.enums.ServiceCategory

/**
 * Curated specialization tag vocabulary — the SERVER-SIDE source of truth.
 *
 * A master picks finer sub-skills beyond the broad [ServiceCategory] (the most
 * expected structured field on RU booking platforms — «специализация»). Keys are
 * stable, language-agnostic identifiers; the frontend (`lib/master-specializations.ts`)
 * mirrors these keys → RU labels. `MasterProfileService` rejects any tag not in
 * [ALL] and caps the count, so the JSONB column never holds arbitrary/abusive input.
 */
object MasterSpecializations {
    val BY_CATEGORY: Map<ServiceCategory, Set<String>> = mapOf(
        ServiceCategory.HAIR to setOf(
            "coloring", "balayage", "highlights", "haircut", "styling", "keratin", "extensions", "hair_treatment",
        ),
        ServiceCategory.NAILS to setOf(
            "manicure", "pedicure", "nail_extension", "nail_design", "gel_polish",
        ),
        ServiceCategory.MAKEUP to setOf(
            "day_makeup", "evening_makeup", "wedding_makeup", "makeup_lessons",
        ),
        ServiceCategory.BROWS_LASHES to setOf(
            "brow_shaping", "brow_tint", "brow_lamination", "lash_extension", "lash_lamination",
        ),
        ServiceCategory.MASSAGE to setOf(
            "classic_massage", "anti_cellulite", "lymphatic", "sport_massage", "face_massage",
        ),
        ServiceCategory.SKINCARE to setOf(
            "facial_cleansing", "peeling", "skincare_treatment", "hardware_cosmetology",
        ),
        ServiceCategory.HAIR_REMOVAL to setOf(
            "waxing", "sugaring", "laser_hair_removal", "electrolysis",
        ),
    )

    /** Flat allowlist of every valid tag key. */
    val ALL: Set<String> = BY_CATEGORY.values.flatten().toSet()

    const val MAX_TAGS = 12
}
