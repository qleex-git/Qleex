package com.qleex.masters.enums

/**
 * Service category taxonomy v2 (2026-06-10) — granular, market-aligned set
 * (YCLIENTS/DIKIDI-style verticals) replacing the original 8 coarse buckets.
 *
 * SINGLE SOURCE OF TRUTH for category values and RU display labels. The
 * frontend mirrors values via the OpenAPI pipeline and labels via
 * `qleex-web/src/lib/categories.tsx` — change BOTH together. DB CHECK
 * constraints on `master_services.category` / `salon_services.category`
 * (V7) must list exactly these enum names; adding a value requires a new
 * migration extending both CHECKs.
 *
 * v1→v2 value mapping (data remap in V7):
 *   HAIR → HAIRCUTS | COLORING (by service-name heuristic)
 *   NAILS → MANICURE | PEDICURE (by service-name heuristic)
 *   BROWS_LASHES → BROWS | LASHES (by service-name heuristic)
 *   SKINCARE → COSMETOLOGY (rename)
 *   MAKEUP / MASSAGE / HAIR_REMOVAL / OTHER unchanged; TATTOO is new.
 */
enum class ServiceCategory(val displayName: String, val sortOrder: Int) {
    HAIRCUTS("Стрижки", 1),
    COLORING("Окрашивание", 2),
    MANICURE("Маникюр", 3),
    PEDICURE("Педикюр", 4),
    BROWS("Брови", 5),
    LASHES("Ресницы", 6),
    MAKEUP("Макияж", 7),
    MASSAGE("Массаж", 8),
    COSMETOLOGY("Косметология", 9),
    HAIR_REMOVAL("Депиляция", 10),
    TATTOO("Тату и перманент", 11),
    OTHER("Другое", 99),
}
