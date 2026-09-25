package com.qleex.security

import com.qleex.common.redis.incrementInWindow
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Duration

/**
 * Rate limiter backed by Redis sliding window counters.
 *
 * Each (IP, category) pair maps to a Redis key with format `rate_limit:{category}:{ip}`.
 * On each request the key is INCRemented; if it's the first write in the window an EXPIRE
 * is set. When the count exceeds the configured maximum the request is rejected with 429.
 *
 * Security-critical categories (otp, verify, staff_login, card_bind) fail-closed when
 * Redis is unavailable — requests are rejected with 503 to prevent brute-force during outage.
 * Non-critical categories fail-open to preserve availability.
 */
@Component
class RateLimitFilter(
    private val props: RateLimitProperties,
    private val clientIpResolver: ClientIpResolver,
    private val meterRegistry: MeterRegistry,
    private val redisTemplate: StringRedisTemplate,
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (!props.enabled) {
            filterChain.doFilter(request, response)
            return
        }

        // Never rate-limit ops endpoints. The Docker healthcheck polls
        // /actuator/health from loopback (127.0.0.1); without this exemption it
        // shares the general per-IP bucket and the container flaps to UNHEALTHY.
        // Health/metrics/liveness must always answer.
        val rawPath = request.servletPath.takeIf { it.isNotEmpty() } ?: request.requestURI
        // Exact `/actuator` or a real sub-path only — a bare startsWith would also
        // exempt an unrelated `/actuator-foo` endpoint from rate limiting.
        if (rawPath == "/actuator" || rawPath.startsWith("/actuator/")) {
            filterChain.doFilter(request, response)
            return
        }

        // Prefer servletPath (Tomcat-decoded, normalized) over requestURI (raw,
        // percent-encoded) so that e.g. /auth/phone/v%65rify resolves to "verify"
        // category rather than falling through to the weaker "auth" bucket.
        // Fall back to requestURI in test environments where MockHttpServletRequest
        // leaves servletPath empty.
        val path = request.servletPath.takeIf { it.isNotEmpty() } ?: request.requestURI
        val category = resolveCategory(path, request.method)
        // For /cities/detect: the request is normally relayed by Next.js
        // middleware on loopback with `X-Qleex-Geo-IP` carrying the real
        // client IP. Without this special-case, every middleware-relayed call
        // shares a single bucket keyed on `127.0.0.1` — production would self-
        // throttle after ~30 visitors/min. Nginx strips X-Qleex-* from public
        // ingress so the header is only trustworthy from a trusted proxy
        // (which `resolveAllowingHeader` enforces).
        val ip = if (category == "geo_detect") {
            clientIpResolver.resolveAllowingHeader(request, GEO_DETECT_TRUSTED_HEADER)
        } else {
            clientIpResolver.resolve(request)
        }
        val limit = categoryLimit(category)
        val key = buildRateLimitKey(category, ip, request)

        val allowed = try {
            redisTemplate.incrementInWindow(key, limit.window) <= limit.maxRequests
        } catch (_: Exception) {
            if (category in SECURITY_CRITICAL_CATEGORIES) {
                // Redis unavailable + security-critical → fail closed (503)
                meterRegistry.counter("rate_limit_redis_down_total", "category", category).increment()
                response.status = 503
                response.contentType = MediaType.APPLICATION_JSON_VALUE
                response.writer.write("""{"success":false,"data":null,"message":null,"error":"Service temporarily unavailable","errorCode":"SERVICE_UNAVAILABLE"}""")
                return
            }
            // Non-critical categories → fail open
            true
        }

        if (allowed) {
            meterRegistry.counter("rate_limit_allowed_total", "category", category).increment()
            filterChain.doFilter(request, response)
        } else {
            meterRegistry.counter("rate_limit_blocked_total", "category", category).increment()
            response.status = 429
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write("""{"success":false,"data":null,"message":null,"error":"Too many requests","errorCode":"RATE_LIMITED"}""")
        }
    }

    private data class CategoryLimit(val maxRequests: Long, val window: Duration)

    companion object {
        // PR-8 of email-system plan: email_mgmt_request gates a change-identity
        // surface; fail-OPEN during a Redis blip would leave only Turnstile
        // (toggleable via TURNSTILE_ENABLED=false in emergencies) standing
        // between an attacker and the OTP-issuing endpoint. Fail-CLOSED
        // matches the otp/verify/staff_login policy.
        private val SECURITY_CRITICAL_CATEGORIES =
            setOf(
                "otp", "verify", "staff_login", "card_bind", "webhook", "email_mgmt_request",
                // V68 — session revoke is account-control. Fail-CLOSED on Redis
                // outage so a blip cannot uncap mass-revoke abuse from a
                // compromised AT.
                "session_revoke",
                // /auth/registration/complete consumes a pending token and
                // creates a real account. Fail-CLOSED on Redis outage so a
                // Redis blip cannot uncap account-creation rate.
                "registration_complete",
                // PR-§11.5 — /admin/email-campaigns/{id}/schedule. Each call
                // runs a SERIALIZABLE TX with a bulk INSERT of up to 10k
                // email_campaign_sends rows. A Redis blip uncapping the
                // 5/hr limit lets a hijacked admin session blow up the
                // table + force lock contention. Fail-closed → 503; the
                // operator retries when Redis is back. Negligible
                // ergonomic cost vs abuse-prevention value.
                "campaign_schedule",
                // B15 — revert-token misuse risk: a compromised mailbox or
                // leaked log can hand an attacker valid revert URLs. Without
                // fail-closed, a Redis blip lets the attacker race-invalidate
                // many tokens; with fail-closed, the operator owns the
                // service-restore decision.
                "email_revert",
                // Stage 3 (phone management) — same posture as email_mgmt_request
                // and email_revert: SMS-billing-exposed surface + identity-swap
                // path. Fail-closed on Redis outage so a blip cannot uncap
                // attacker probing the per-(IP, target-number) surface for
                // existence enumeration or revert-token bulk invalidation.
                "phone_mgmt_request",
                "phone_revert",
                // Stage 4 — identity management surface. Same posture as
                // phone_mgmt_request: identity-mutation paths must fail-CLOSED
                // on Redis down so a blip cannot uncap attacker probing the
                // /connect surface (id_token replay tries, sub-enumeration
                // via IDENTITY_ALREADY_BOUND timing).
                "identity_mgmt_request",
                "identity_disconnect",
                "identity_nonce",
                // Staff passkey self-management — factor changes are privileged events; a Redis
                // blip must not uncap a stolen-AT enroll/strip/recovery-regenerate loop.
                "mfa_mgmt",
                // T1.1 walk-in + T1.2 client-import both create `users` rows (stubs) and/or buffer
                // a large multipart body in memory. A Redis blip must NOT uncap mass stub-creation
                // or a memory-pressure flood from a single IP → fail-CLOSED (503), not fail-open.
                "walk_in", "csv_import", "csv_import_dryrun",
                // T2.2 — calendar-sync connect triggers an OUTBOUND fetch to a master-supplied URL
                // (SSRF-probe surface even with the URL guard). A Redis blip must not uncap probing.
                "caldav_connect",
            )

        /**
         * Internal-only header carrying the real client IP for /cities/detect
         * when relayed by Next.js middleware. Mirrors
         * [com.qleex.cities.CityDetectionService.QLEEX_GEO_IP_HEADER]; kept as
         * a string literal here to avoid a security→cities package dependency.
         */
        private const val GEO_DETECT_TRUSTED_HEADER = "X-Qleex-Geo-IP"
    }

    // Rate-limit category taxonomy. Each category maps to a max-request/window pair.
    // Key = IP + category. Categories are mutually exclusive (first match wins).
    //
    // otp              | /auth/phone/request, /email/request, /telegram/intent | 5/min   | OTP generation abuse
    // staff_login      | /auth/staff/                                          | 5/15min | Staff brute-force prevention
    // verify           | any path containing /verify + change-confirm          | 10/min  | OTP brute-force prevention
    // email_mgmt_request | /me/email/add + /change-request                     | 10/hr   | Email-mgmt OTP issue + identity-swap
    // phone_mgmt_request | /me/phone/add + /verify-add + /change-request       | 10/hr   | Phone-mgmt OTP issue + identity-swap (SMS-billed)
    // email_revert     | POST /public/email/revert                             | 5/hr/(ip,token) | Revert token bulk-invalidation
    // phone_revert     | GET+POST /public/phone/revert                         | 5/hr/(ip,token) | Revert token bulk-invalidation
    // session_revoke   | DELETE /me/sessions/{id} + revoke-other               | 10/min  | Account-control mutations
    // mfa_mgmt         | /app/me/mfa/ (passkey enroll/remove + recovery regen) | 10/15min| Staff factor-change abuse (fail-closed)
    // auth             | /auth/ (catch-all)                                    | 20/min  | General auth rate limit
    // webhook          | /webhooks/                                            | 300/min | Payment webhook throughput
    // card_bind        | /app/cards/bind                                       | 5/hr    | Sensitive card binding
    // card_ops         | /app/cards/ (catch-all)                               | 10/hr   | Card operations
    // booking_create   | POST /app/bookings                                    | 5/min   | Booking spam prevention
    // gift_card_check  | /app/gift-cards/check                                 | 5/min   | Gift card enumeration
    // csv_export       | /admin/audit/export                                   | 1/hr    | Resource-intensive export
    // csv_import       | /app/masters/me/clients/import (commit/revert)        | 10/hr   | Multipart parse + stub creation (fail-closed)
    // csv_import_dryrun| /app/masters/me/clients/import/{inspect,preview}      | 60/hr   | Dry-run parse, no writes (fail-closed)
    // campaign_preview | /admin/email-campaigns/{id}/preview                   | 30/min  | EXISTS-heavy audience query
    // campaign_schedule| /admin/email-campaigns/{id}/schedule                  | 5/hr    | SERIALIZABLE bulk-INSERT
    // analytics        | POST /public/events                                   | 20/min  | Anonymous analytics ingest
    // default          | everything else                                       | 100/min | Default
    fun resolveCategory(path: String, method: String): String = when {
        path.startsWith("/api/v1/auth/phone/request") ||
            path.startsWith("/api/v1/auth/email/request") ||
            // Magic-link request issues a single-use credential to an email — an
            // OTP-class endpoint. Its path does NOT start with `/auth/email/request`,
            // so without this it would fall into the `auth` catch-all (20/min) instead
            // of matching its sibling email-OTP-request limit (5/min). The `/verify`
            // counterpart is already covered by the `verify` category below.
            path.startsWith("/api/v1/auth/email/magic-link/request") ||
            path.startsWith("/api/v1/auth/telegram/intent") -> "otp"
        path.startsWith("/api/v1/auth/staff/") -> "staff_login"
        // /me/email/change-confirm and /me/phone/change-confirm don't contain
        // "/verify" so they would otherwise fall into "default" (100/min). Map
        // to "verify" so per-IP protection on identity-swap matches what
        // /me/email/verify-add and /me/phone/verify-add get. Fail-CLOSED on
        // Redis down via SECURITY_CRITICAL_CATEGORIES membership.
        path == "/api/v1/app/me/email/change-confirm" -> "verify"
        path == "/api/v1/app/me/phone/change-confirm" -> "verify"
        // Stage 4 — step-up reauth endpoint. Treated as `verify` because it
        // verifies a fresh OTP against the user's existing phone/email
        // identity. fail-CLOSED via SECURITY_CRITICAL_CATEGORIES. Without
        // this mapping the path falls into `default` (100/min) which would
        // let a stolen-OTP attacker burn through brute-force attempts before
        // the per-OTP max-attempts (5) hard-stop fires.
        path.startsWith("/api/v1/app/me/auth/reauth") -> "verify"
        // Exact branches whose path CONTAINS "/verify" must sit ABOVE the generic
        // catch-all — `when` is first-match. Placed further down they were dead code:
        // /me/phone/verify-add got 10/min (600/hr) instead of its 10/hr cap (Review
        // M2, see phone_mgmt_request below), and /me/mfa/register/verify got `verify`
        // instead of `mfa_mgmt`. Pinned by RateLimitFilterTest.
        path == "/api/v1/app/me/phone/verify-add" -> "phone_mgmt_request"
        path.startsWith("/api/v1/app/me/mfa/") -> "mfa_mgmt"
        path.contains("/verify") -> "verify"
        // Two-stage registration completion. The 32-byte opaque token is the
        // primary protection (brute-force is computationally infeasible in
        // the 10-min TTL window), but defense-in-depth: a single IP should not
        // fire >10/min of /complete calls. Each legitimate completion is one
        // POST per user signup. Mapped to a dedicated category (not "verify")
        // so the SECURITY_CRITICAL_CATEGORIES membership applies fail-closed
        // behaviour on Redis outages.
        path == "/api/v1/auth/registration/complete" -> "registration_complete"
        path.startsWith("/api/v1/auth/") -> "auth"
        path.startsWith("/api/v1/webhooks/") -> "webhook"
        path.startsWith("/api/v1/app/cards/bind") -> "card_bind"
        path.startsWith("/api/v1/app/cards") -> "card_ops"
        // T1.1 — walk-in find-or-creates a phone-stub / name-only STUB per call (a master-controlled
        // write). Own bucket so it can't ride the 100/min "default" for mass identity creation.
        path == "/api/v1/app/bookings/walk-in" && method == "POST" -> "walk_in"
        path == "/api/v1/app/bookings" && method == "POST" -> "booking_create"
        // Email-management OTP-issuing endpoints (PR-8 of email-system plan §9.1).
        // Per-IP cap orthogonal to per-user limits already enforced by OtpCodeService.
        // Caps a compromised single user account from generating cross-account spam,
        // and caps a single attacker IP from probing existence of N email addresses
        // by spraying /me/email/add with target addresses.
        path == "/api/v1/app/me/email/add" ||
            path == "/api/v1/app/me/email/change-request" -> "email_mgmt_request"
        // Stage 3 phone-management OTP-issuing + identity-mutating endpoints.
        // SMS billing makes the abuse posture stricter than email — a 10/hr/IP
        // cap matches email's `email_mgmt_request` but the attacker pays
        // nothing while we burn ₽1.5-3 per SMS. Service-layer 48h cooldown +
        // per-(identifier × type) OTP rate-limit are the user-scoped layers;
        // this filter caps the per-IP enumeration (spraying different target
        // numbers from one IP).
        //
        // Review M2: `verify-add` is included here (not just in the `verify`
        // catch-all at 10/min) because /add issues an OTP at 10/hr and the
        // matching /verify-add must be capped at the same rate per IP —
        // otherwise an attacker harvesting OTPs across many ATs from one IP
        // gets 10/hr issued + 600/hr verifies, eroding the IP-level cap. The
        // OTP-layer 5-attempts-per-identifier hard stop still applies; this
        // is defence-in-depth across multiple identifiers.
        // (`/me/phone/verify-add` → same bucket, matched above the `/verify` catch-all.)
        path == "/api/v1/app/me/phone/add" ||
            path == "/api/v1/app/me/phone/change-request" -> "phone_mgmt_request"
        // Stage-3-tail (cancel-from-UI): DELETE /me/phone/change → same
        // 10/hr/IP cap as the rest of phone management. A stolen AT
        // looping cancel calls is bounded; the SOC counter
        // `phone.management.cancel.identity_drift` plus the
        // `change_cancel`-tagged action counter remain the per-user signal.
        path == "/api/v1/app/me/phone/change" && method == "DELETE" -> "phone_mgmt_request"
        // Stage 4 identity-management — connect paths route here. 10/hr per IP
        // (mirror of phone_mgmt_request rationale). Disconnect goes to its
        // dedicated `identity_disconnect` (5/hr) below; nonce-issue goes to
        // `identity_nonce` (20/hr — higher because each connect attempt
        // requires a fresh nonce roundtrip).
        path.startsWith("/api/v1/app/me/identities/connect/") -> "identity_mgmt_request"
        path == "/api/v1/app/me/identities/connect-nonce" -> "identity_nonce"
        path.startsWith("/api/v1/app/me/identities/") && method == "DELETE" -> "identity_disconnect"
        // Staff passkey self-management (register/options + verify, credential DELETE,
        // recovery-code regenerate). Each register/options call mints a fresh Redis challenge,
        // so a stolen 5-min staff AT could otherwise cycle 100/min on the `default` category.
        // 10/15min/IP + fail-CLOSED on Redis down (factor changes are privileged events).
        // (`/me/mfa/` → mfa_mgmt is matched above the `/verify` catch-all.)
        path == "/api/v1/app/gift-cards/check" -> "gift_card_check"
        // V68 / Stage-2 session-management. DELETE one + POST revoke-other
        // are account-control mutations: an attacker holding a valid AT on
        // one compromised device could otherwise sweep every other session
        // in a tight loop before the victim notices. 10/min/IP is loose
        // enough for legitimate "clean up all my devices" workflows but
        // cuts mass-enumeration. GET is read-only — leave in "default".
        (path.startsWith("/api/v1/app/me/sessions") && method == "DELETE") ||
            (path == "/api/v1/app/me/sessions/revoke-other" && method == "POST") ->
            "session_revoke"
        path.startsWith("/api/v1/admin/audit/export") -> "csv_export"
        path == "/api/v1/admin/staff/access-review.csv" -> "csv_export"
        // T1.2 — client-base import (the backend's only multipart endpoints). Each call buffers up to
        // 10MB and parses it → own tight buckets, fail-CLOSED (SECURITY_CRITICAL) so a Redis blip
        // can't uncap a memory-pressure flood. Distinct from csv_export (read) — csv_import WRITES.
        //
        // Split by cost and effect: the template is a static generated file (no upload at all), and
        // inspect/preview are dry runs the wizard legitimately repeats while the master fixes the
        // sheet / header row / column mapping. Keeping all of them in the 10/hr write bucket would
        // let one careful mapping session exhaust the master's ability to actually import.
        path == "/api/v1/app/masters/me/clients/import/template" -> "default"
        path == "/api/v1/app/masters/me/clients/import/inspect" ||
            path == "/api/v1/app/masters/me/clients/import/preview" -> "csv_import_dryrun"
        path.startsWith("/api/v1/app/masters/me/clients/import") -> "csv_import"
        // T2.2 — calendar-sync connect makes an OUTBOUND fetch to a master-supplied URL → own tight,
        // fail-CLOSED bucket so a Redis blip can't uncap SSRF probing. Manual sync also fetches.
        path == "/api/v1/app/masters/me/calendar-sync/connect" && method == "POST" -> "caldav_connect"
        path.startsWith("/api/v1/app/masters/me/calendar-sync/") && path.endsWith("/sync") && method == "POST" -> "caldav_sync"
        // 152-ФЗ data-export endpoint surfaced на /settings/privacy. DB-level cooldown 1/24h
        // блокирует actual ZIP generation, но без category каждый IP может делать 100 fruitless
        // FOR UPDATE acquisitions/min. Категория ограничивает на edge.
        path.startsWith("/api/v1/app/me/data-export") -> "data_export"
        // GeoIP city-resolve. Per-user IP can hit it once on first visit + once
        // when cookie expires (1 year later). Bot scanning the endpoint to
        // probe IP→city DB shouldn't get more than 10/min.
        path == "/api/v1/public/cities/detect" -> "geo_detect"
        // PR-§11.5 B2 — admin campaign /preview. EXISTS-correlated queries
        // scan users + bookings + consent + suppressions. Cap one IP at 30/min
        // so a misconfigured filter (e.g. registeredAfter very old + every
        // boolean nullable) can't get hammered by an over-zealous admin
        // re-clicking. Per-admin keying would be cleaner but the existing
        // filter is IP-based; admin pool is small so IP key approximates.
        path.startsWith("/api/v1/admin/email-campaigns/") && path.endsWith("/preview") -> "campaign_preview"
        // PR-§11.5 B3 — admin campaign /schedule. SERIALIZABLE TX +
        // bulk INSERT of up to 10k send rows. 5/hour per IP — a real
        // operator schedules at most a couple of campaigns per day.
        path.startsWith("/api/v1/admin/email-campaigns/") && path.endsWith("/schedule") -> "campaign_schedule"
        // B15 — public revert endpoint. Token-based identity-swap-undo path.
        // Without the per-token component in the rate-limit key, a single IP
        // can chew through 100 distinct revert-token guesses per minute on
        // the default category; with composite key, 5/hr per (IP, token-prefix)
        // means an attacker scanning a leaked log of revert URLs is forced to
        // distribute across many IPs.
        path == "/api/v1/public/email/revert" && method == "POST" -> "email_revert"
        // Stage 3 phone-revert. Same composite-key strategy as email_revert
        // (see buildRateLimitKey) so a leaked-link bulk-invalidation attack
        // from one IP can't grind through many tokens.
        //
        // Review L9: GET ALSO mapped here (email surface is POST-only). SMS-
        // link-preview scanners may HEAD/GET the revert link before the user
        // clicks; without the cap, a scanner fanning out across many IPs
        // could still hit one IP at default 100/min triggering 100 DB reads
        // per minute via findActiveRevertable. Composite key by token-prefix
        // means legitimate retry by the same user gets the full budget.
        path == "/api/v1/public/phone/revert" -> "phone_revert"
        // M10 — public analytics ingestion. TrackEventsDto already caps the
        // batch size at 50 via @Size, but without a category the endpoint
        // falls into "default" (100/min) and a single IP can flood
        // analytics_events with 5000 events/min. Keep authenticated
        // /app/events in "default" because authenticated users have
        // user-level rate-limits via the auth flow.
        path == "/api/v1/public/events" && method == "POST" -> "analytics"
        // Public city-demand waitlist write: permitAll + anonymous rows are NOT
        // deduped, so each POST writes a permanent row. Same flood risk as the
        // analytics ingest above — give it the same tight anonymous-write bucket
        // instead of the 5x-looser 100/min "default".
        path == "/api/v1/public/city-waitlist" && method == "POST" -> "city_waitlist"
        // Slot-accurate availability catalog. Public + expensive (Stage-2
        // computes real slots for up to the candidate cap), so a tighter per-IP
        // cap than the 100/min default blunts it as a DoS vector. The plain
        // /public/masters list stays in "default".
        path == "/api/v1/public/masters/availability" -> "masters_availability"
        // Public testimonial showcase (/reviews marketing page). Anonymous + runs several aggregate
        // queries + a photo batch load per call → tighter than the 100/min default to blunt DoS
        // amplification. Fail-OPEN (NOT security-critical): a Redis blip must not take down the public
        // marketing page.
        path == "/api/v1/public/reviews/showcase" && method == "GET" -> "public_reviews_showcase"
        // SEO landing aggregates. Anonymous + runs up to three aggregate queries per
        // MISS, but Redis-cached (10 min) and CDN-cacheable (max-age=3600), so the
        // steady-state cost is near zero. Looser than the other public-aggregate
        // buckets on purpose: the callers are (a) crawlers walking city × category
        // and (b) the Next.js SSR server, which relays MANY distinct landings from a
        // SINGLE IP — a 20/min cap would throttle our own renderer. Fail-OPEN (not
        // SECURITY_CRITICAL): a Redis blip must not blank the marketing surface.
        path == "/api/v1/public/landings/summary" && method == "GET" -> "landing_aggregates"
        // Push token (un)registration — an authenticated write that inserts a row and loads the
        // user's endpoints for eviction. Own bucket so it can't ride the loose 100/min "default".
        path.startsWith("/api/v1/app/push/") && (method == "POST" || method == "DELETE") -> "push_register"
        else -> "default"
    }

    /**
     * B15 — Build the Redis key. Most categories key on (category, IP). The
     * `email_revert` category extends the key with the first 8 chars of a
     * SHA-256 hash of the token query param, so the limit becomes per-IP-and-
     * per-token-attempt rather than per-IP across all tokens. Defeats the
     * abuse where one attacker IP holding leaked revert URLs probes the
     * endpoint to invalidate them in bulk.
     *
     * Hashing the token rather than including the raw value avoids leaking
     * the (random) token into Redis logs/dumps. 8 hex chars = 32 bits =
     * 4.3e9-cardinality bucket — enough that legitimate retries (refresh
     * within a minute) hit the same bucket, accidental collisions across
     * distinct tokens are vanishingly rare.
     */
    private fun buildRateLimitKey(category: String, ip: String, request: HttpServletRequest): String =
        when (category) {
            "email_revert", "phone_revert" -> {
                // Phone revert uses query param `t` (shorter URL for SMS)
                // while email keeps the legacy `token` — accept either.
                val token = request.getParameter("token")
                    ?: request.getParameter("t")
                    ?: ""
                val hashPrefix = if (token.isBlank()) "no-token" else java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(token.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                    .take(8)
                "rate_limit:$category:$ip:$hashPrefix"
            }
            else -> "rate_limit:$category:$ip"
        }

    private fun categoryLimit(category: String): CategoryLimit = when (category) {
        "otp" -> CategoryLimit(5, Duration.ofMinutes(1))
        "staff_login" -> CategoryLimit(5, Duration.ofMinutes(15))
        "verify" -> CategoryLimit(10, Duration.ofMinutes(1))
        // Two-stage registration completion. A real user POSTs /complete exactly
        // once per signup. 10/min/IP is generous — defense-in-depth on top of
        // the 32-byte opaque token (which is the actual protection).
        "registration_complete" -> CategoryLimit(10, Duration.ofMinutes(1))
        "auth" -> CategoryLimit(20, Duration.ofMinutes(1))
        "webhook" -> CategoryLimit(300, Duration.ofMinutes(1))
        "card_bind" -> CategoryLimit(5, Duration.ofHours(1))
        "card_ops" -> CategoryLimit(10, Duration.ofHours(1))
        "booking_create" -> CategoryLimit(5, Duration.ofMinutes(1))
        "walk_in" -> CategoryLimit(30, Duration.ofMinutes(1)) // generous for a busy salon; blocks mass stub creation
        // Push token (un)registration: app launch + token rotation + multi-device. 20/min/IP is
        // ample for honest use (incl. a few devices behind NAT) yet blocks endpoint-churn abuse.
        "push_register" -> CategoryLimit(20, Duration.ofMinutes(1))
        "caldav_connect" -> CategoryLimit(5, Duration.ofHours(1)) // each connect triggers an outbound fetch
        "caldav_sync" -> CategoryLimit(20, Duration.ofHours(1)) // manual re-sync of a connected calendar
        "csv_import" -> CategoryLimit(10, Duration.ofHours(1)) // heavy multipart parse; a master imports their base rarely
        // Dry runs (inspect/preview): same parse cost, no writes. The mapping wizard repeats them
        // while the master corrects the sheet / header row / columns, so a session must not eat the
        // commit budget — but still capped and fail-closed (each call buffers up to 10MB).
        "csv_import_dryrun" -> CategoryLimit(60, Duration.ofHours(1))
        // 10/hr matches the plan §9.1 cap. Legitimate "I'm just adding my email"
        // is one request per user per session — the per-IP cap exists to block
        // an attacker spraying targets, not to throttle the honest path.
        "email_mgmt_request" -> CategoryLimit(10, Duration.ofHours(1))
        // Stage 3 phone-management. Same per-IP cap as email_mgmt_request —
        // legitimate "attach a phone" is one POST per user per session, and
        // SMS billing makes the abuse cost ratio strongly favour stricter caps.
        "phone_mgmt_request" -> CategoryLimit(10, Duration.ofHours(1))
        // Stage 4 identity-management connect paths — 10/hr/IP same as
        // phone/email. Per-user attempt limits handled inside the service
        // (cooldown / step-up); this is the per-IP enumeration cap.
        "identity_mgmt_request" -> CategoryLimit(10, Duration.ofHours(1))
        // Disconnect tighter (5/hr) — disconnecting many identities in a
        // burst is account-takeover signature. The burst-detector in
        // IdentityManagementService emits an audit at 3/10min; this filter
        // is a complementary IP-level cap.
        "identity_disconnect" -> CategoryLimit(5, Duration.ofHours(1))
        "mfa_mgmt" -> CategoryLimit(10, Duration.ofMinutes(15))
        // Nonce-issue must permit one per connect attempt; 20/hr leaves
        // headroom for user retries without flooding Redis.
        "identity_nonce" -> CategoryLimit(20, Duration.ofHours(1))
        "gift_card_check" -> CategoryLimit(5, Duration.ofMinutes(1))
        "session_revoke" -> CategoryLimit(10, Duration.ofMinutes(1))
        "csv_export" -> CategoryLimit(1, Duration.ofHours(1))
        "data_export" -> CategoryLimit(3, Duration.ofMinutes(1))
        // 30/min: covers legitimate parallel-tab opens (5 tabs × 1 detect each
        // before any cookie lands = 5 calls in <1s) plus link-prefetches in
        // Chrome that can fire 2-3 invisible requests per hover. The endpoint
        // itself is cheap (Redis lookup OR Nginx-header parse, no DB), so the
        // ceiling is set by abuse-tolerance not by load.
        "geo_detect" -> CategoryLimit(30, Duration.ofMinutes(1))
        // Availability catalog: 30/min/IP. Covers a user actively changing
        // date/time/filters (each a fresh request) plus a couple of tabs, while
        // capping the expensive Stage-2 path well below the 100/min default.
        "masters_availability" -> CategoryLimit(30, Duration.ofMinutes(1))
        "campaign_preview" -> CategoryLimit(30, Duration.ofMinutes(1))
        "campaign_schedule" -> CategoryLimit(5, Duration.ofHours(1))
        // B15 — 5/hr per (IP, token-hash-prefix). Real human clicks the email
        // link at most once; 5 is plenty for browser-prefetch + accidental
        // refresh. Composite key (see buildRateLimitKey) means an attacker
        // with many leaked tokens can't bulk-invalidate from one IP.
        "email_revert" -> CategoryLimit(5, Duration.ofHours(1))
        "phone_revert" -> CategoryLimit(5, Duration.ofHours(1))
        // M10 — anonymous analytics. 20/min × @Size(max=50) per batch = up
        // to 1000 events/min/IP which is plenty for legitimate SPA-on-a-
        // browser-tab usage and well below DB-saturation thresholds. Not
        // SECURITY_CRITICAL — failing open during a Redis blip on a
        // loss-tolerant analytics pipe is acceptable.
        "analytics" -> CategoryLimit(20, Duration.ofMinutes(1))
        // Public city-demand waitlist write: permitAll + anonymous rows are NOT deduped, so each
        // POST is a permanent row. Same tight anonymous-write bucket as analytics ingest (20/min/IP)
        // instead of the 5x-looser 100/min default — blunts flooding of the "which city next" signal.
        "city_waitlist" -> CategoryLimit(20, Duration.ofMinutes(1))
        "public_reviews_showcase" -> CategoryLimit(20, Duration.ofMinutes(1))
        // SEO landings: 60/min/IP. Higher than the 20/min public-aggregate siblings
        // because the SSR renderer fans MANY landing URLs out from one IP, and the
        // per-request cost is a Redis hit in the common case. Still well under the
        // 100/min default so a scraper walking the full city × category matrix is
        // capped.
        "landing_aggregates" -> CategoryLimit(60, Duration.ofMinutes(1))
        else -> CategoryLimit(100, Duration.ofMinutes(1))
    }
}
