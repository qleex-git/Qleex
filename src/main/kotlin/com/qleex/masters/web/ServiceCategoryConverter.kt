package com.qleex.masters.web

import com.qleex.masters.enums.ServiceCategory
import org.springframework.core.convert.converter.Converter

/**
 * Binds `?category=` request params to [ServiceCategory], mapping the retired
 * taxonomy-v1 names to their v2 equivalents first. Mirrors the frontend
 * LEGACY_CATEGORY_ALIASES (src/lib/categories.tsx) so stale deep-links /
 * bookmarks / native-app traffic carrying a v1 value get a graceful result
 * instead of HTTP 400. Unknown values still throw (→ 400), unchanged.
 */
class ServiceCategoryConverter : Converter<String, ServiceCategory> {

    private val legacyAliases = mapOf(
        "HAIR" to ServiceCategory.HAIRCUTS,
        "NAILS" to ServiceCategory.MANICURE,
        "BROWS_LASHES" to ServiceCategory.BROWS,
        "SKINCARE" to ServiceCategory.COSMETOLOGY,
    )

    override fun convert(source: String): ServiceCategory {
        val value = source.trim().uppercase()
        return legacyAliases[value] ?: ServiceCategory.valueOf(value)
    }
}
