package com.qleex.common.config

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@Configuration
class ClockConfig(
    @Value("\${app.clock.fixed:}") private val fixedInstant: String = "",
) {
    private val log = LoggerFactory.getLogger(ClockConfig::class.java)

    @Bean
    fun clock(): Clock {
        if (fixedInstant.isNotBlank()) {
            val instant = Instant.parse(fixedInstant)
            log.warn("[E2E] Using fixed clock: {}", instant)
            return Clock.fixed(instant, ZoneId.of("Europe/Moscow"))
        }
        return Clock.systemDefaultZone()
    }
}
