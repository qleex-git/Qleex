package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventDto
import org.springframework.stereotype.Component
import java.net.URI

/**
 * REDUCED mode field contract:
 *  - sessionId: NULL
 *  - pageUrl: path only (query stripped)
 *  - referrer: origin only (scheme+host), null on parse failure
 *  - timestamp: truncated to hour boundary
 *  - properties: PII stripped (handled separately by existing sanitizer)
 *
 * Fail-closed: malformed URLs → null, never throw, never widen data exposure.
 */
@Component
class AnalyticsEventReducer {

    fun reduce(dto: TrackEventDto): TrackEventDto = dto.copy(
        sessionId = null,
        pageUrl = safeStripQuery(dto.pageUrl),
        referrer = safeExtractOrigin(dto.referrer),
        timestamp = dto.timestamp?.let { it - (it % HOUR_MS) },
    )

    private fun safeStripQuery(url: String?): String? {
        if (url == null) return null
        val idx = url.indexOf('?')
        return if (idx >= 0) url.substring(0, idx) else url
    }

    private fun safeExtractOrigin(referrer: String?): String? {
        if (referrer.isNullOrBlank()) return null
        return try {
            val uri = URI(referrer)
            if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val HOUR_MS = 3_600_000L
    }
}
