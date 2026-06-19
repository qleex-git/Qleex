package com.qleex.chat.ws

import com.qleex.security.JwtService
import org.slf4j.LoggerFactory
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.stereotype.Component

/**
 * Authenticates STOMP connections. `/ws` is permitAll at the HTTP layer (the upgrade handshake
 * carries no usable auth from a browser), so THIS interceptor is the only gate:
 *
 * - On CONNECT it reads the JWT from the STOMP `Authorization` native header (NOT a query param —
 *   that would leak into access logs), validates it, and binds the principal. The principal name
 *   is the userId so `convertAndSendToUser(userId, …)` routes correctly. Invalid/missing/expired
 *   tokens are rejected hard (the connection is refused).
 * - On SUBSCRIBE it allows only user-scoped destinations (the `/user/` prefix) — a client may
 *   only receive its own per-user queues, never a shared topic or another user's queue.
 */
@Component
class JwtStompChannelInterceptor(
    private val jwtService: JwtService,
) : ChannelInterceptor {

    private val log = LoggerFactory.getLogger(JwtStompChannelInterceptor::class.java)

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java)
            ?: return message

        when (accessor.command) {
            StompCommand.CONNECT -> authenticate(accessor)
            StompCommand.SUBSCRIBE -> authorizeSubscription(accessor)
            else -> {}
        }
        return message
    }

    private fun authenticate(accessor: StompHeaderAccessor) {
        val token = accessor.getFirstNativeHeader("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw org.springframework.messaging.MessagingException("Missing Authorization")

        if (!jwtService.isTokenValid(token)) {
            throw org.springframework.messaging.MessagingException("Invalid token")
        }
        val userId = jwtService.extractUserId(token)
        val role = runCatching { jwtService.extractRole(token) }.getOrNull()
        val authorities = role?.let { listOf(SimpleGrantedAuthority("ROLE_$it")) } ?: emptyList()
        // Principal name == userId → user-destination routing (/user/{userId}/queue/...).
        accessor.user = UsernamePasswordAuthenticationToken(userId.toString(), null, authorities)
        log.debug("WS authenticated user {}", userId)
    }

    private fun authorizeSubscription(accessor: StompHeaderAccessor) {
        if (accessor.user == null) {
            throw org.springframework.messaging.MessagingException("Not authenticated")
        }
        val dest = accessor.destination ?: throw org.springframework.messaging.MessagingException("No destination")
        // Spring scopes user-prefixed destinations to the authenticated principal automatically;
        // anything else (a shared topic, another user's queue) is rejected.
        if (!dest.startsWith("/user/")) {
            throw org.springframework.messaging.MessagingException("Forbidden destination")
        }
    }
}
