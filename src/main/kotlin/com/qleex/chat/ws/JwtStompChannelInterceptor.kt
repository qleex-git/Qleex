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
    private val clock: java.time.Clock,
) : ChannelInterceptor {

    private val log = LoggerFactory.getLogger(JwtStompChannelInterceptor::class.java)

    // Per-session last-typing-frame timestamp (epoch ms) for the flood guard. Bounded by live
    // sessions; entries are dropped on DISCONNECT.
    private val lastTypingFrameMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java)
            ?: return message

        when (accessor.command) {
            StompCommand.CONNECT -> authenticate(accessor)
            StompCommand.SUBSCRIBE -> authorizeSubscription(accessor)
            StompCommand.SEND -> if (!allowSend(accessor)) return null // drop flooded typing frames
            StompCommand.DISCONNECT -> accessor.sessionId?.let { lastTypingFrameMs.remove(it) }
            else -> {}
        }
        return message
    }

    /** Flood guard: typing frames are ephemeral; cap them at one per [TYPING_MIN_INTERVAL_MS] per session. */
    private fun allowSend(accessor: StompHeaderAccessor): Boolean {
        val dest = accessor.destination ?: return true
        if (!(dest.startsWith("/app/chat/") && dest.endsWith("/typing"))) return true
        val sid = accessor.sessionId ?: return true
        val now = clock.millis()
        val last = lastTypingFrameMs[sid]
        if (last != null && now - last < TYPING_MIN_INTERVAL_MS) return false
        lastTypingFrameMs[sid] = now
        return true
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
        // Surface (V27 `srf`) is intentionally NOT enforced here: chat is userId-scoped and
        // surface-agnostic (the same user may be a master on master.* and a client on the client
        // host with one userId). convertAndSendToUser(userId) routes correctly regardless, so
        // binding to a surface would add no security and would break legit cross-surface use.
        val role = runCatching { jwtService.extractRole(token) }.getOrNull()
        val authorities = role?.let { listOf(SimpleGrantedAuthority("ROLE_$it")) } ?: emptyList()
        // Principal name == userId → user-destination routing (/user/{userId}/queue/...).
        accessor.user = UsernamePasswordAuthenticationToken(userId.toString(), null, authorities)
        log.debug("WS authenticated user {}", userId)
    }

    private companion object {
        // The only destinations a client may subscribe to. A client subscribes to its OWN
        // user-queues by the bare `/user/queue/...` form (Spring scopes them to the principal);
        // it never needs `/user/<id>/...`. Restricting to an exact set means a crafted SUBSCRIBE
        // to `/user/<victimId>/queue/chat` or a shared `/topic/...` is rejected outright.
        val ALLOWED_SUBSCRIPTIONS = setOf(
            "/user/queue/chat", "/user/queue/unread", "/user/queue/typing", "/user/queue/read",
        )
        const val TYPING_MIN_INTERVAL_MS = 1500L
    }

    private fun authorizeSubscription(accessor: StompHeaderAccessor) {
        if (accessor.user == null) {
            throw org.springframework.messaging.MessagingException("Not authenticated")
        }
        val dest = accessor.destination ?: throw org.springframework.messaging.MessagingException("No destination")
        if (dest !in ALLOWED_SUBSCRIPTIONS) {
            throw org.springframework.messaging.MessagingException("Forbidden destination")
        }
    }
}
