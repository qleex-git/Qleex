package com.qleex.salons

import com.qleex.common.exception.NotFoundException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Share-ready deep links for salon listings on Russian map platforms.
 *
 * DIKIDI-funnel pattern: a client who browses Yandex Maps / 2GIS / Google
 * Maps should be able to discover the salon, tap the listing, and land on
 * the Qleex booking page. We can't write third-party listings ourselves
 * yet, but we can provide share links staff can paste into promo content
 * ("Мы на Yandex Maps / 2GIS") that open a pre-filled search on the
 * provider, landing on the salon if its listing exists.
 *
 * These are 302 redirects — no HTML, no client-side code. The search
 * string is `{salon name} {salon address}`, URL-encoded. Non-ASCII is
 * fine: all three providers accept UTF-8 queries.
 *
 * Providers are allowlisted so the redirect surface stays bounded — we
 * never accept arbitrary provider URLs in query params.
 */
@RestController
class SalonExternalMapController(
    private val salonService: SalonService,
) {
    @GetMapping("/api/v1/public/salons/{salonId}/open-in/{provider}")
    fun openInExternalMap(
        @PathVariable salonId: UUID,
        @PathVariable provider: String,
    ): ResponseEntity<Void> {
        val salon = salonService.getActiveSalonEntity(salonId)

        val query = buildString {
            append(salon.name)
            if (!salon.address.isNullOrBlank()) {
                append(" ")
                append(salon.address)
            }
        }.let { URLEncoder.encode(it, StandardCharsets.UTF_8) }

        val redirect = when (provider.lowercase()) {
            "yandex" -> "https://yandex.ru/maps/?text=$query"
            "2gis" -> "https://2gis.ru/search/$query"
            "google" -> "https://www.google.com/maps/search/?api=1&query=$query"
            else -> throw NotFoundException(
                "Неизвестный провайдер: yandex, 2gis, google",
            )
        }

        return ResponseEntity.status(HttpStatus.FOUND)
            .location(URI.create(redirect))
            .build()
    }
}
