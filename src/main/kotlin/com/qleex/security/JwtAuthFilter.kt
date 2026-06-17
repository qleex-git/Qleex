package com.qleex.security

import com.qleex.auth.AccessTokenBlocklistService
import com.qleex.auth.RequestSurfaceResolver
import com.qleex.masters.MasterActivityService
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserRepository
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

@Component
class JwtAuthFilter(
    private val jwtService: JwtService,
    private val userRepository: UserRepository,
    private val masterActivityService: MasterActivityService,
    private val accessTokenBlocklistService: AccessTokenBlocklistService,
    // Default instance keeps sliced security tests (no @Component scan) constructing
    // without an explicit bean; the full context injects the singleton. Stateless.
    private val requestSurfaceResolver: RequestSurfaceResolver = RequestSurfaceResolver(),
) : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /**
         * Statuses that reject authenticated requests at the filter level
         * (HTTP 401, no controller invocation).
         *
         * `PENDING_DELETION` is intentionally ABSENT: during the 30-day
         * grace window the subject retains the right to access + export
         * their data (152-ФЗ ст. 14), revoke the deletion request, and
         * complete pending operations. Authenticated traffic is allowed;
         * if the eventual deletion finalises, the status flips to DELETED
         * and this filter starts blocking. The grace-window data export
         * captures pre-deletion PII as a point-in-time snapshot — see
         * [com.qleex.users.DataExportService.export] KDoc on the
         * export ↔ erasure race.
         */
        private val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val authHeader = request.getHeader("Authorization")
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response)
            return
        }

        val token = authHeader.substring(7)
        if (!jwtService.isTokenValid(token)) {
            filterChain.doFilter(request, response)
            return
        }

        val userId = runCatching { jwtService.extractUserId(token) }.getOrNull()
            ?: run { filterChain.doFilter(request, response); return }

        // Reject tokens issued before the per-user "not-before" cutoff — set when refresh-token
        // reuse is detected (AuthService.refresh). This invalidates all outstanding access tokens
        // on the compromised account without tracking individual token IDs.
        val issuedAtMs = runCatching { jwtService.extractIssuedAtMs(token) }.getOrNull()
        if (issuedAtMs != null && accessTokenBlocklistService.isRevoked(userId, issuedAtMs)) {
            filterChain.doFilter(request, response)
            return
        }

        val user = userRepository.findById(userId).orElse(null)
            ?: run { filterChain.doFilter(request, response); return }

        // Block suspended, banned, or deleted users immediately
        if (user.status in BLOCKED_STATUSES) {
            filterChain.doFilter(request, response)
            return
        }

        // Cross-surface isolation (defence-in-depth): reject a token whose bound
        // surface (`srf` claim) differs from the surface this request came from.
        // Stops a session minted on one subdomain (e.g. master.qleex.com) from
        // being replayed on another (admin/support). Enforced ONLY when BOTH are
        // known — a legacy token without `srf`, or a non-browser request whose
        // surface can't be resolved (no Origin), is left unauthenticated-by-this-
        // check (i.e. allowed through), so mobile / server / legacy traffic is
        // never broken. The host-only session cookies are the primary control.
        val tokenSurface = runCatching { jwtService.extractSurface(token) }.getOrNull()
        val requestSurface = requestSurfaceResolver.resolveOrNull(request)
        if (tokenSurface != null && requestSurface != null && tokenSurface != requestSurface) {
            log.debug("Rejecting token: surface mismatch (token={}, request={})", tokenSurface, requestSurface)
            // Definitive "wrong surface" — return a bare 401 so the BFF triggers
            // re-login instead of an ambiguous 403 (which it can't distinguish
            // from a missing-role denial). This never fires for legitimate
            // same-host traffic; requestSurface is null for api/mobile/legacy
            // callers, so they are unaffected.
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            return
        }

        // Use live DB role, not stale JWT claim — role changes take effect immediately
        val roleEnum = user.role
        val roleName = roleEnum.name

        val authorities = buildList {
            add(SimpleGrantedAuthority("ROLE_$roleName"))
            if (roleEnum.isStaff) add(SimpleGrantedAuthority("STAFF"))
            RolePermissions.forRole(roleEnum).forEach { add(SimpleGrantedAuthority("PERM_${it.name}")) }
        }

        val authentication = UsernamePasswordAuthenticationToken(user, null, authorities)
        authentication.details = WebAuthenticationDetailsSource().buildDetails(request)
        SecurityContextHolder.getContext().authentication = authentication
        MDC.put("userId", user.id.toString())

        if (roleEnum == Role.MASTER) {
            runCatching { masterActivityService.touchLastActive(user.id!!) }
        }

        filterChain.doFilter(request, response)
    }
}
