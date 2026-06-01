package com.qleex.masters.dto

import java.time.LocalDate

/**
 * Paginated result of the slot-accurate availability catalog
 * (`GET /api/v1/public/masters/availability`). Distinct from the plain
 * `/public/masters` list (which stays `List<MasterProfileSummaryDto>`) so the
 * legacy contract is untouched.
 *
 * @property total     survivors (masters with a real free slot in-window)
 *                      *within the candidate window* — NOT a DB-wide count.
 *                      When [truncated] is true the true total may be higher.
 * @property truncated Stage-1 hit the candidate cap; results are bounded and the
 *                     UI must not present [total] as an exact, complete count.
 * @property degraded  Stage-2 slot computation timed out / failed and the result
 *                     fell back to an unfiltered catalog list (no slot data).
 * @property suggestedNextDate earliest date any *candidate* (pre-window-filter)
 *                     has a free slot, for the "next available date" escape
 *                     hatch — populated even when [items] is empty.
 */
data class MasterCatalogPage(
    val items: List<MasterProfileSummaryDto>,
    val total: Int,
    val page: Int,
    val size: Int,
    val truncated: Boolean = false,
    val degraded: Boolean = false,
    val suggestedNextDate: LocalDate? = null,
)
