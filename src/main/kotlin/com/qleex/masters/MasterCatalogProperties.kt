package com.qleex.masters

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Public-catalog visibility policy — the SINGLE source of truth for whether a
 * master must have a declared tax status (НПД/ИП/ООО) to appear in the public
 * catalog, on their detail page, and in the sitemap.
 *
 * `requireTaxDeclaration` defaults **false** for the offline-settlement era:
 * tax declaration was removed from master onboarding and returns only when
 * payments launch (see `legal-full-plan.md` + `docs/runbooks/master-catalog-tax-gate.md`).
 *
 * Deliberately NOT derived from `app.payments.enabled`: coupling the two would
 * make every not-yet-declared master vanish from the catalog the instant payments
 * flip ON (a silent visibility cliff + support storm). This independent flag is
 * flipped to `true` only AFTER masters backfill their tax status — a planned
 * migration, not a side effect.
 *
 * Read by ALL THREE public-catalog gates so they never diverge (split-brain):
 * - [com.qleex.masters.repository.MasterProfileRepository.searchMasters] (list)
 * - [com.qleex.masters.MasterCatalogService.isMasterPubliclyVisible] (detail / slots / slug)
 * - [com.qleex.seo.SitemapService.masterEntries] (SEO sitemap)
 *
 * Auto-registered via `@ConfigurationPropertiesScan` on `Application.kt`.
 * Env override: `APP_MASTERS_CATALOG_REQUIRE_TAX_DECLARATION=true`.
 */
@ConfigurationProperties(prefix = "app.masters.catalog")
data class MasterCatalogProperties(
    val requireTaxDeclaration: Boolean = false,
)
