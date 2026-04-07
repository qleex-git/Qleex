package com.qleex.seo

import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.repository.SalonRepository
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class SitemapController(
    private val masterProfileRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
) {

    @GetMapping("/api/v1/public/sitemap/masters", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun masterSitemap(): ResponseEntity<List<SitemapEntry>> {
        val masters = masterProfileRepository.findAllByIsActiveTrue()
        val entries = masters.map { mp ->
            val path = mp.slug?.let { "/masters/$it" } ?: "/masters/${mp.id}"
            SitemapEntry(
                path = path,
                updatedAt = mp.updatedAt.toString(),
            )
        }
        return ResponseEntity.ok(entries)
    }

    @GetMapping("/api/v1/public/sitemap/salons", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun salonSitemap(): ResponseEntity<List<SitemapEntry>> {
        val salons = salonRepository.findAllByIsActiveTrue()
        val entries = salons.map { salon ->
            SitemapEntry(
                path = "/salons/${salon.id}",
                updatedAt = salon.updatedAt.toString(),
            )
        }
        return ResponseEntity.ok(entries)
    }
}

data class SitemapEntry(
    val path: String,
    val updatedAt: String,
)
