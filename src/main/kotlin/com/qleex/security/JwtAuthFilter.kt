package com.qleex.security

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
) : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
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

        val user = userRepository.findById(userId).orElse(null)
            ?: run { filterChain.doFilter(request, response); return }

        // Block suspended, banned, or deleted users immediately
        if (user.status in BLOCKED_STATUSES) {
            filterChain.doFilter(request, response)
            return
        }

        val role = jwtService.extractRole(token)
        val roleEnum = runCatching { Role.valueOf(role) }.getOrNull()
        if (roleEnum == null) {
            log.warn("SECURITY: unknown role '{}' in JWT for userId={}", role, userId)
            filterChain.doFilter(request, response)
            return
        }

        val authorities = buildList {
            add(SimpleGrantedAuthority("ROLE_$role"))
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
