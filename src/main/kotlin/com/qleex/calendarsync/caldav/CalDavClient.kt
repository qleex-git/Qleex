package com.qleex.calendarsync.caldav

import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.net.HttpURLConnection
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * T2.2 — minimal CalDAV-over-Basic-auth HTTP client (Yandex 360 / Apple iCloud / generic CalDAV, all of
 * which accept an app-specific password via Basic auth). Built on Spring `RestClient` like every other
 * outbound adapter (mirrors FnsNpdStatusAdapter); CalDAV's non-standard verbs (REPORT) go through
 * `.method(HttpMethod.valueOf(...))`. Google (OAuth-only) is intentionally NOT handled here — deferred.
 *
 * Credentials are passed in plaintext by the caller (the sync service decrypts them); this client never
 * touches the encrypted store and never logs the password.
 */
@Component
class CalDavClient {
    private val log = LoggerFactory.getLogger(javaClass)

    private val rest: RestClient = RestClient.builder()
        .requestFactory(
            // Disable redirect-following (SSRF defence-in-depth: a trusted CalDAV host must not be able
            // to 302 us to an internal target). HttpURLConnection follows redirects by default.
            object : SimpleClientHttpRequestFactory() {
                override fun prepareConnection(connection: HttpURLConnection, httpMethod: String) {
                    super.prepareConnection(connection, httpMethod)
                    connection.instanceFollowRedirects = false
                }
            }.apply {
                setConnectTimeout(CONNECT_TIMEOUT_MS)
                setReadTimeout(READ_TIMEOUT_MS)
            },
        )
        .build()

    /** REPORT calendar-query: returns the raw 207-multistatus XML of VEVENTs overlapping [from, to). */
    fun reportBusy(collectionUrl: String, username: String, password: String, from: Instant, to: Instant): String {
        val body = calendarQuery(from, to)
        return try {
            rest.method(HttpMethod.valueOf("REPORT"))
                .uri(collectionUrl)
                .header(HttpHeaders.AUTHORIZATION, basic(username, password))
                .header("Depth", "1")
                .contentType(MediaType.APPLICATION_XML)
                .body(body)
                .exchange { _, response ->
                    // exchange() skips default status handling → check it ourselves (a 401 must surface
                    // as an error, not be parsed as "0 events"). 207 Multi-Status is the CalDAV success.
                    val status = response.statusCode
                    if (!status.is2xxSuccessful && status.value() != 207) {
                        throw CalDavException("CalDAV REPORT returned ${status.value()}")
                    }
                    // Bound the buffered body (DoS: a malicious/misconfigured server could stream GBs).
                    val bytes = response.body.readNBytes(MAX_RESPONSE_BYTES + 1)
                    if (bytes.size > MAX_RESPONSE_BYTES) throw CalDavException("CalDAV response exceeds $MAX_RESPONSE_BYTES bytes")
                    String(bytes, Charsets.UTF_8)
                }
                ?: ""
        } catch (e: RestClientException) {
            log.warn("CalDAV REPORT failed for {}: {}", redactUrl(collectionUrl), e.message)
            throw CalDavException("REPORT failed: ${e.message}", e)
        }
    }

    /** PUT an event (create or replace). Returns the server ETag if provided. Idempotent on [uid]. */
    fun putEvent(collectionUrl: String, username: String, password: String, uid: String, ics: ByteArray): String? {
        val url = eventUrl(collectionUrl, uid)
        return try {
            val response = rest.put()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, basic(username, password))
                .contentType(MediaType.parseMediaType("text/calendar; charset=utf-8"))
                .body(ics)
                .retrieve()
                .toBodilessEntity()
            response.headers.eTag
        } catch (e: RestClientException) {
            log.warn("CalDAV PUT failed for event {} at {}: {}", uid, redactUrl(collectionUrl), e.message)
            throw CalDavException("PUT failed: ${e.message}", e)
        }
    }

    /** DELETE an event. A 404 (already gone) is treated as success. */
    fun deleteEvent(collectionUrl: String, username: String, password: String, uid: String) {
        val url = eventUrl(collectionUrl, uid)
        try {
            rest.delete()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, basic(username, password))
                .retrieve()
                .toBodilessEntity()
        } catch (e: HttpClientErrorException) {
            // Tolerate "not found" — the goal state (event absent) is already met. Typed status check
            // (not a brittle message.contains("404")).
            if (e.statusCode.value() == 404) return
            log.warn("CalDAV DELETE failed for event {} at {}: {}", uid, redactUrl(collectionUrl), e.message)
            throw CalDavException("DELETE failed: ${e.statusCode}", e)
        } catch (e: RestClientException) {
            log.warn("CalDAV DELETE failed for event {} at {}: {}", uid, redactUrl(collectionUrl), e.message)
            throw CalDavException("DELETE failed: ${e.message}", e)
        }
    }

    private fun eventUrl(collectionUrl: String, uid: String): String =
        collectionUrl.trimEnd('/') + "/" + uid.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".ics"

    private fun basic(username: String, password: String): String =
        "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))

    private fun calendarQuery(from: Instant, to: Instant): String = """
        <?xml version="1.0" encoding="utf-8" ?>
        <c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
          <d:prop><d:getetag/><c:calendar-data/></d:prop>
          <c:filter>
            <c:comp-filter name="VCALENDAR">
              <c:comp-filter name="VEVENT">
                <c:time-range start="${UTC_BASIC.format(from)}" end="${UTC_BASIC.format(to)}"/>
              </c:comp-filter>
            </c:comp-filter>
          </c:filter>
        </c:calendar-query>
        """.trimIndent()

    /** Strip any userinfo + query from a URL before logging (never leak credentials/tokens). */
    private fun redactUrl(url: String): String = url.substringBefore('?').replace(Regex("//[^@/]*@"), "//")

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 15_000
        // Cap the buffered REPORT response (a master's whole-calendar busy list is tiny; 8 MiB is
        // generous). Bounds the SSRF/DoS surface of a hostile or misconfigured CalDAV server.
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private val UTC_BASIC: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC)
    }
}

class CalDavException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
