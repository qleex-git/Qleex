package com.qleex.chat

import com.qleex.common.exception.BusinessRuleException
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

/**
 * Runtime gate for pair-chat (direct master⇄client messaging). OFF by default and the kill-switch:
 * flipping `APP_CHAT_PAIR_CHAT_ENABLED=false` + recreating the container stops every relationship
 * send/open path server-side, regardless of a stale frontend. Mirrors PaymentsFeatureFlag.
 */
@ConfigurationProperties(prefix = "app.chat.pair-chat")
data class PairChatProperties(
    val enabled: Boolean = false,
    val maxInitiationsPerDay: Int = 20,
)

@Component
class PairChatFeatureFlag(val props: PairChatProperties) {
    val isEnabled: Boolean get() = props.enabled

    /** 404-equivalent guard: when off, relationship chat does not exist for callers. */
    fun requireEnabled() {
        if (!props.enabled) throw BusinessRuleException("Раздел недоступен")
    }
}
