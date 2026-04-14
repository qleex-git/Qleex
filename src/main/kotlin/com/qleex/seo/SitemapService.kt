package com.qleex.seo

import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class SitemapService(
    private val masterProfileRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
) {
    companion object {
        private const val PAGE_SIZE = 500
    }

    fun masterEntries(): List<SitemapEntry> {
        val result = mutableListOf<SitemapEntry>()
        var page = 0
        while (true) {
            val batch = masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(page, PAGE_SIZE))
            batch.forEach { mp ->
                val path = mp.slug?.let { "/masters/$it" } ?: "/masters/${mp.id}"
                result.add(SitemapEntry(path = path, updatedAt = mp.updatedAt.toString()))
            }
            if (!batch.hasNext()) break
            page++
        }
        return result
    }

    fun salonEntries(): List<SitemapEntry> =
        salonRepository.findAllByIsActiveTrue().map { salon ->
            SitemapEntry(path = "/salons/${salon.id}", updatedAt = salon.updatedAt.toString())
        }
}
