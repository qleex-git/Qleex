package com.qleex.salons.dto

/**
 * Result envelope for `GET /api/v1/public/salons/search`.
 *
 * `truncated = true` when the unbounded match count exceeds the per-page
 * cap (e.g. 500 results on a zoomed-out map). The frontend uses this
 * to show a "Приблизьте масштаб, чтобы увидеть больше" banner instead of
 * silently clipping the list.
 */
data class SalonSearchResultDto(
    val items: List<SalonListingDto>,
    val total: Long,
    val truncated: Boolean,
)
