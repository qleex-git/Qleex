package com.qleex.seo

import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@RestController
class SitemapController(
    private val sitemapService: SitemapService,
) {

    @GetMapping("/api/v1/public/sitemap/masters", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun masterSitemap(): ResponseEntity<List<SitemapEntry>> =
        ResponseEntity.ok(sitemapService.masterEntries())

    @GetMapping("/api/v1/public/sitemap/salons", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun salonSitemap(): ResponseEntity<List<SitemapEntry>> =
        ResponseEntity.ok(sitemapService.salonEntries())
}

data class SitemapEntry(
    val path: String,
    val updatedAt: String,
)
