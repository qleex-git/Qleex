package com.qleex.masters.dto

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.ServiceCategory
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

data class MasterCatalogFilters(
    val city: String? = null,
    val salonId: UUID? = null,
    val q: String? = null,
    val sort: MasterSort = MasterSort.DEFAULT,
    val category: ServiceCategory? = null,
    val priceMinKopecks: Int? = null,
    val priceMaxKopecks: Int? = null,
    val minRating: Double? = null,
    val availableToday: Boolean = false,
    val today: LocalDate? = null,
    val todayDow: String? = null,
) {
    companion object {
        fun from(
            city: String?,
            salonId: UUID?,
            q: String?,
            sort: MasterSort,
            category: ServiceCategory?,
            priceMin: Int?,
            priceMax: Int?,
            minRating: Double?,
            availableToday: Boolean?,
            clock: Clock,
        ): MasterCatalogFilters {
            if (priceMin != null && priceMin < 0)
                throw BusinessRuleException("priceMin must be >= 0")
            if (priceMax != null && priceMax < 0)
                throw BusinessRuleException("priceMax must be >= 0")
            if (priceMin != null && priceMax != null && priceMin > priceMax)
                throw BusinessRuleException("priceMin must be <= priceMax")
            if (minRating != null && (minRating < 0 || minRating > 5))
                throw BusinessRuleException("minRating must be between 0 and 5")

            val isAvailableToday = availableToday == true
            val today = if (isAvailableToday) LocalDate.now(clock) else null
            val todayDow = today?.dayOfWeek?.name

            return MasterCatalogFilters(
                city = city,
                salonId = salonId,
                q = q?.trim()?.takeIf { it.isNotBlank() },
                sort = sort,
                category = category,
                priceMinKopecks = priceMin?.times(100),
                priceMaxKopecks = priceMax?.times(100),
                minRating = minRating,
                availableToday = isAvailableToday,
                today = today,
                todayDow = todayDow,
            )
        }
    }
}
