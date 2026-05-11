package com.qleex.auth.sender

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.mock

class SmsSenderStartupValidatorTest {

    @Test
    fun `throws when no SmsSender bean registered`() {
        val validator = SmsSenderStartupValidator(null, SenderProperties())
        assertThrows<IllegalStateException> { validator.validate() }
    }

    @Test
    fun `passes when SmsSender is present with default properties`() {
        val validator = SmsSenderStartupValidator(mock<SmsSender>(), SenderProperties())
        assertDoesNotThrow { validator.validate() }
    }

    @Test
    fun `does not throw when smsc-ru enabled but sender is blank — logs warning only`() {
        // F5 audit-2026-05-09: blank sender is a WARN, not a hard startup failure.
        // smsc.ru will use a generic sender; deliverability degrades but OTP still works.
        val props = SenderProperties(
            smscRu = SenderProperties.SmscRuProps(enabled = true, apikey = "key", sender = ""),
        )
        val validator = SmsSenderStartupValidator(mock<SmsSender>(), props)
        assertDoesNotThrow { validator.validate() }
    }

    @Test
    fun `passes when smsc-ru enabled and sender is set`() {
        val props = SenderProperties(
            smscRu = SenderProperties.SmscRuProps(enabled = true, apikey = "key", sender = "Qleex"),
        )
        val validator = SmsSenderStartupValidator(mock<SmsSender>(), props)
        assertDoesNotThrow { validator.validate() }
    }
}
