package com.qleex.security

import ch.qos.logback.classic.spi.ILoggingEvent
import com.fasterxml.jackson.core.JsonGenerator
import net.logstash.logback.composite.loggingevent.MdcJsonProvider

/**
 * Logstash JSON provider: подменяет MdcJsonProvider, чтобы все MDC values проходили через
 * [LogPiiMasker] перед сериализацией.
 *
 * Защита на случай если call-site по ошибке кладёт телефон/email в MDC
 * (`MDC.put("userPhone", phone)` вместо `MDC.put("userId", id)`).
 *
 * Подключается в logback-spring.xml вместо штатного `<mdc>...</mdc>` блока внутри LogstashEncoder.
 */
class PiiMaskingMdcJsonProvider : MdcJsonProvider() {
    override fun writeTo(generator: JsonGenerator, event: ILoggingEvent) {
        val mdc = event.mdcPropertyMap ?: return
        if (mdc.isEmpty()) return
        // mimic MdcJsonProvider: respect includeMdcKeyName allowlist if set; otherwise emit all.
        val allowed = includeMdcKeyNames
        val effectiveAllow: Set<String>? = allowed?.toSet()?.takeIf { it.isNotEmpty() }
        for ((key, value) in mdc) {
            if (effectiveAllow != null && key !in effectiveAllow) continue
            generator.writeStringField(key, LogPiiMasker.maskOrRedact(value))
        }
    }
}
