package com.qleex.security

import com.qleex.audit.AuditService
import com.qleex.auth.StaffAudience
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Restricts the admin / support hosts to an allowlisted set of CIDRs.
 *
 * - **Disabled** when `app.security.staff-ip-allowlist` is empty (the default) — pass-through.
 * - Only applies to staff hosts (`admin.*` / `support.*`, via [StaffAudience.fromHost]); the client
 *   host is never restricted.
 * - The client IP is resolved by [ClientIpResolver] (XFF-spoof-safe: forwarded headers are trusted
 *   only from configured trusted proxies), so the allowlist can't be bypassed with a forged XFF.
 * - **Log-only by default** (`staff-ip-allowlist-enforce=false`): a non-allowlisted IP is audited
 *   (`STAFF_IP_BLOCKED`) + metered but allowed through, so operators can validate the allowlist
 *   against real traffic for ~a week before flipping enforcement on (returns 403).
 *
 * Runs pre-auth (no user context) — `actorId` is null in the audit row. Placed after
 * CorrelationIdFilter so the requestId MDC is populated, and before RateLimitFilter.
 */
@Component
class StaffIpAllowlistFilter(
    private val props: IpSecurityProperties,
    private val clientIpResolver: ClientIpResolver,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
) : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val allowlist = props.staffIpAllowlist.filter { it.isNotBlank() }
        if (allowlist.isEmpty()) {
            chain.doFilter(request, response)
            return
        }
        // Only guard the admin/support hosts.
        if (StaffAudience.fromHost(request.getHeader("Host")) == null) {
            chain.doFilter(request, response)
            return
        }
        val ip = clientIpResolver.resolve(request)
        if (clientIpResolver.isInAnyCidr(ip, allowlist)) {
            chain.doFilter(request, response)
            return
        }

        // Not allowlisted. Never log the full IP at INFO to avoid noise/PII; the audit row carries it.
        auditService.log(
            action = "STAFF_IP_BLOCKED",
            entityType = "AUTH",
            ipAddress = ip,
            reason = if (props.staffIpAllowlistEnforce) "enforced" else "log-only",
            requestId = MDC.get("requestId"),
        )
        meterRegistry.counter(
            "auth.staff_ip_blocked",
            "mode", if (props.staffIpAllowlistEnforce) "enforce" else "log_only",
        ).increment()

        if (!props.staffIpAllowlistEnforce) {
            chain.doFilter(request, response) // log-only rollout phase
            return
        }
        response.status = HttpServletResponse.SC_FORBIDDEN
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("""{"success":false,"error":"IP_NOT_ALLOWED"}""")
    }
}
