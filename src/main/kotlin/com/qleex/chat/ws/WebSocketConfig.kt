package com.qleex.chat.ws

import com.qleex.security.CorsProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer

/**
 * Real-time chat transport (M4). Gated behind `app.chat.realtime.enabled` (default false) so it
 * can be dark-launched and enabled in prod only after the nginx `/ws` upgrade block is verified
 * with `wscat`. When disabled this config (and the SimpMessagingTemplate bean) doesn't load, so
 * [ChatRealtimePublisher] becomes a no-op and the app falls back to polling.
 *
 * Simple in-memory broker — correct for the single prod VM (all sessions on one node). A future
 * multi-node deploy would need an external broker relay / Redis Pub/Sub.
 */
@Configuration
@ConditionalOnProperty(name = ["app.chat.realtime.enabled"], havingValue = "true")
@EnableWebSocketMessageBroker
class WebSocketConfig(
    private val corsProperties: CorsProperties,
    private val jwtStompChannelInterceptor: JwtStompChannelInterceptor,
) : WebSocketMessageBrokerConfigurer {

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry.addEndpoint("/ws")
            .setAllowedOrigins(*corsProperties.allowedOrigins.toTypedArray())
        // No SockJS — modern browsers + the nginx Upgrade block handle raw WebSocket.
    }

    override fun configureMessageBroker(registry: MessageBrokerRegistry) {
        registry.enableSimpleBroker("/queue", "/topic")
        registry.setApplicationDestinationPrefixes("/app")
        registry.setUserDestinationPrefix("/user")
    }

    override fun configureClientInboundChannel(registration: ChannelRegistration) {
        registration.interceptors(jwtStompChannelInterceptor)
    }
}
