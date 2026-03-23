package com.qleex.common.response

import org.springframework.data.domain.Page

data class PagedResponse<T>(
    val items: List<T>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
)

object PaginationDefaults {
    const val DEFAULT_PAGE_SIZE = 50
    const val MAX_PAGE_SIZE = 200
}

fun <T : Any> Page<T>.toPagedResponse(): PagedResponse<T> = PagedResponse(
    items = content,
    page = number,
    size = size,
    totalElements = totalElements,
    totalPages = totalPages,
    hasNext = hasNext(),
)
