package com.qleex.security

import ch.qos.logback.classic.spi.ILoggingEvent
import com.fasterxml.jackson.core.JsonGenerator
import net.logstash.logback.composite.loggingevent.MessageJsonProvider

/**
 * Logstash JSON provider: подменяет MessageJsonProvider, чтобы поле `message` в JSON-лог-event
 * проходило через [LogPiiMasker] до сериализации.
 *
 * Подключается в logback-spring.xml внутри LogstashEncoder (prod/staging профили):
 * ```xml
 * <encoder class="net.logstash.logback.encoder.LogstashEncoder">
 *   <provider class="com.qleex.security.PiiMaskingJsonProvider"/>
 *   ...
 * </encoder>
 * ```
 *
 * При наличии этого provider'а нужно отключить дефолтный `<message/>` provider — иначе будет два
 * поля. LogstashEncoder автоматически собирает providers через композицию.
 */
class PiiMaskingJsonProvider : MessageJsonProvider() {
    override fun writeTo(generator: JsonGenerator, event: ILoggingEvent) {
        val masked = LogPiiMasker.maskOrRedact(event.formattedMessage)
        generator.writeStringField(fieldName ?: "message", masked)
    }
}
