package com.qleex.seo

import com.qleex.masters.MasterCatalogProperties
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.enums.UserStatus
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class SitemapService(
    private val masterProfileRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
    private val catalogProperties: MasterCatalogProperties,
) {
    companion object {
        private const val PAGE_SIZE = 500

        /**
         * F92: master profiles whose owning user is in one of these statuses
         * must NOT appear in the public sitemap. `findAllByIsActiveTrue` does
         * not gate on user status, so a banned master or one in the 30-day
         * deletion grace window would otherwise leak into search-engine
         * indexes despite no longer being a customer-facing resource.
         */
        private val EXCLUDED_USER_STATUSES = setOf(UserStatus.BANNED, UserStatus.PENDING_DELETION, UserStatus.DELETED, UserStatus.SUSPENDED)
    }

    fun masterEntries(): List<SitemapEntry> {
        val result = mutableListOf<SitemapEntry>()
        var page = 0
        while (true) {
            // V23 — only APPROVED profiles belong in the public sitemap;
            // PENDING/REJECTED/BLOCKED must not leak into search-engine indexes.
            val batch = masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(
                com.qleex.masters.enums.MasterModerationStatus.APPROVED,
                PageRequest.of(page, PAGE_SIZE),
            )
            batch.forEach { mp ->
                if (mp.user.status in EXCLUDED_USER_STATUSES) return@forEach
                // Stay in lockstep with the catalog/detail tax-visibility policy —
                // a master hidden from the catalog must not leak into the sitemap.
                if (catalogProperties.requireTaxDeclaration && mp.taxStatus == TaxStatus.NOT_SET) return@forEach
                val path = mp.slug?.let { "/masters/$it" } ?: "/masters/${mp.id}"
                result.add(SitemapEntry(path = path, updatedAt = mp.updatedAt.toString()))
            }
            if (!batch.hasNext()) break
            page++
        }
        return result
    }

    fun salonEntries(): List<SitemapEntry> {
        val result = mutableListOf<SitemapEntry>()
        var page = 0
        while (true) {
            val batch = salonRepository.findAllByIsActiveTrue(PageRequest.of(page, PAGE_SIZE))
            batch.forEach { salon ->
                result.add(SitemapEntry(path = "/salons/${salon.id}", updatedAt = salon.updatedAt.toString()))
            }
            if (!batch.hasNext()) break
            page++
        }
        return result
    }
}
