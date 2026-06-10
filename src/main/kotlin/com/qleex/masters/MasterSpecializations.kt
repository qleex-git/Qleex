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
 *
 * Taxonomy v2 (2026-06-10): regrouped under the granular category set. Every
 * pre-v2 key is preserved verbatim — masters' stored `specialization_tags`
 * JSONB stays valid without a data migration. TATTOO keys are new.
 */
object MasterSpecializations {
    val BY_CATEGORY: Map<ServiceCategory, Set<String>> = mapOf(
        ServiceCategory.HAIRCUTS to setOf(
            "haircut", "styling", "keratin", "extensions", "hair_treatment",
        ),
        ServiceCategory.COLORING to setOf(
            "coloring", "balayage", "highlights",
        ),
        ServiceCategory.MANICURE to setOf(
            "manicure", "nail_extension", "nail_design", "gel_polish",
        ),
        ServiceCategory.PEDICURE to setOf(
            "pedicure",
        ),
        ServiceCategory.BROWS to setOf(
            "brow_shaping", "brow_tint", "brow_lamination",
        ),
        ServiceCategory.LASHES to setOf(
            "lash_extension", "lash_lamination",
        ),
        ServiceCategory.MAKEUP to setOf(
            "day_makeup", "evening_makeup", "wedding_makeup", "makeup_lessons",
        ),
        ServiceCategory.MASSAGE to setOf(
            "classic_massage", "anti_cellulite", "lymphatic", "sport_massage", "face_massage",
        ),
        ServiceCategory.COSMETOLOGY to setOf(
            "facial_cleansing", "peeling", "skincare_treatment", "hardware_cosmetology",
        ),
        ServiceCategory.HAIR_REMOVAL to setOf(
            "waxing", "sugaring", "laser_hair_removal", "electrolysis",
        ),
        ServiceCategory.TATTOO to setOf(
            "pmu_brows", "pmu_lips", "pmu_eyeliner",
        ),
    )

    /** Flat allowlist of every valid tag key. */
    val ALL: Set<String> = BY_CATEGORY.values.flatten().toSet()

    const val MAX_TAGS = 12
}
