package com.qleex.seo

import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

@RestController
class SitemapController(
    private val sitemapService: SitemapService,
) {

    /**
     * F97: cache the sitemap aggressively. The frontend's `sitemap.xml`
     * generator + crawler hits drove a paginating DB query on every
     * request. 1-hour `Cache-Control: public, max-age=3600` keeps fresh
     * data flowing without re-running the full scan per crawl.
     */
    private val cacheControl: CacheControl = CacheControl.maxAge(Duration.ofHours(1)).cachePublic()

    @GetMapping("/api/v1/public/sitemap/masters", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun masterSitemap(): ResponseEntity<List<SitemapEntry>> =
        ResponseEntity.ok().cacheControl(cacheControl).body(sitemapService.masterEntries())

    @GetMapping("/api/v1/public/sitemap/salons", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun salonSitemap(): ResponseEntity<List<SitemapEntry>> =
        ResponseEntity.ok().cacheControl(cacheControl).body(sitemapService.salonEntries())
}

data class SitemapEntry(
    val path: String,
    val updatedAt: String,
)
