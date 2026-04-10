package com.qleex.seo

import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class SitemapService(
    private val masterProfileRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
) {

    fun masterEntries(): List<SitemapEntry> =
        masterProfileRepository.findAllByIsActiveTrue().map { mp ->
            val path = mp.slug?.let { "/masters/$it" } ?: "/masters/${mp.id}"
            SitemapEntry(path = path, updatedAt = mp.updatedAt.toString())
        }

    fun salonEntries(): List<SitemapEntry> =
        salonRepository.findAllByIsActiveTrue().map { salon ->
            SitemapEntry(path = "/salons/${salon.id}", updatedAt = salon.updatedAt.toString())
        }
}
