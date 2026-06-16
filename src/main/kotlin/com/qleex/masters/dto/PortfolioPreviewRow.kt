package com.qleex.masters.dto

import java.util.UUID

/**
 * Flat projection row for catalog-card portfolio previews. Selected directly via
 * a JPQL constructor expression so the query fetches only the master FK id + the
 * two URL columns — no [com.qleex.masters.entity.MasterProfile] proxy is ever
 * initialised, so there is no hidden N+1 when callers group by [masterId]
 * (the prior entity-returning query relied on Hibernate's FK-id optimisation,
 * which a future mapping change could silently break).
 */
data class PortfolioPreviewRow(
    val masterId: UUID,
    val mediumUrl: String?,
    val url: String,
) {
    /** Display-size URL preferred; falls back to the original. */
    val displayUrl: String get() = mediumUrl ?: url
}
