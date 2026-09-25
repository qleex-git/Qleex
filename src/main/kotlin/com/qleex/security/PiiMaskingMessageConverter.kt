package com.qleex.security

import ch.qos.logback.classic.pattern.MessageConverter
import ch.qos.logback.classic.spi.ILoggingEvent

/**
 * Logback PatternLayout converter: `%piiMsg`.
 *
 * Вызывает [LogPiiMasker.mask] над `event.formattedMessage` перед записью в console/file appender.
 * Использовать вместо `%msg` в logback-spring.xml: `... %piiMsg%n`.
 */
class PiiMaskingMessageConverter : MessageConverter() {
    override fun convert(event: ILoggingEvent): String =
        LogPiiMasker.maskOrRedact(super.convert(event))
}
