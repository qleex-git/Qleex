package com.qleex.chat.ws

import com.qleex.security.JwtService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.messaging.MessagingException
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageBuilder
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class JwtStompChannelInterceptorTest {

    @Mock lateinit var jwtService: JwtService
    @Mock lateinit var channel: MessageChannel

    private val clock = java.time.Clock.fixed(java.time.Instant.parse("2025-06-01T08:00:00Z"), java.time.ZoneOffset.UTC)
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    private fun connectMessage(authHeader: String?): org.springframework.messaging.Message<*> {
        val accessor = StompHeaderAccessor.create(StompCommand.CONNECT)
        accessor.setLeaveMutable(true)
        if (authHeader != null) accessor.setNativeHeader("Authorization", authHeader)
        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    private fun subscribeMessage(dest: String, authed: Boolean): org.springframework.messaging.Message<*> {
        val accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE)
        accessor.setLeaveMutable(true)
        accessor.destination = dest
        if (authed) accessor.user = org.springframework.security.authentication.UsernamePasswordAuthenticationToken(userId.toString(), null, emptyList())
        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    @Test
    fun `valid CONNECT binds the principal to the userId`() {
        whenever(jwtService.isTokenValid("good")).thenReturn(true)
        whenever(jwtService.extractUserId("good")).thenReturn(userId)
        whenever(jwtService.extractRole(any())).thenReturn("CLIENT")
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)

        val out = interceptor.preSend(connectMessage("Bearer good"), channel)
        val acc = StompHeaderAccessor.wrap(out!!)
        assertNotNull(acc.user)
        assertEquals(userId.toString(), acc.user!!.name)
    }

    @Test
    fun `missing token is rejected`() {
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)
        assertThrows(MessagingException::class.java) {
            interceptor.preSend(connectMessage(null), channel)
        }
    }

    @Test
    fun `invalid token is rejected`() {
        whenever(jwtService.isTokenValid("bad")).thenReturn(false)
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)
        assertThrows(MessagingException::class.java) {
            interceptor.preSend(connectMessage("Bearer bad"), channel)
        }
    }

    @Test
    fun `subscribe to a non-user destination is rejected`() {
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)
        assertThrows(MessagingException::class.java) {
            interceptor.preSend(subscribeMessage("/topic/all", authed = true), channel)
        }
    }

    @Test
    fun `subscribe to own user queue is allowed`() {
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)
        val out = interceptor.preSend(subscribeMessage("/user/queue/chat", authed = true), channel)
        assertNotNull(out)
    }

    @Test
    fun `typing flood guard drops a rapid second frame in the same session`() {
        val interceptor = JwtStompChannelInterceptor(jwtService, clock)
        val sessionAttrs = mutableMapOf<String, Any>() // shared across frames = same session
        fun typingSend(): org.springframework.messaging.Message<*> {
            val a = StompHeaderAccessor.create(StompCommand.SEND)
            a.setLeaveMutable(true)
            a.destination = "/app/chat/00000000-0000-0000-0000-0000000000bb/typing"
            a.sessionId = "sess-1"
            a.sessionAttributes = sessionAttrs
            return MessageBuilder.createMessage(ByteArray(0), a.messageHeaders)
        }
        // Same fixed clock → second frame is within the throttle window and is dropped (null).
        assertNotNull(interceptor.preSend(typingSend(), channel))
        org.junit.jupiter.api.Assertions.assertNull(interceptor.preSend(typingSend(), channel))
    }
}
