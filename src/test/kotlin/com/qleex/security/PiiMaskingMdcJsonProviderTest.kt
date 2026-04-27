package com.qleex.security

import ch.qos.logback.classic.spi.ILoggingEvent
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonGenerator
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import java.io.StringWriter

class PiiMaskingMdcJsonProviderTest {

    private fun render(provider: PiiMaskingMdcJsonProvider, mdc: Map<String, String>): String {
        val event = mock(ILoggingEvent::class.java)
        whenever(event.mdcPropertyMap).thenReturn(mdc)
        val sw = StringWriter()
        val gen: JsonGenerator = JsonFactory().createGenerator(sw)
        gen.writeStartObject()
        provider.writeTo(gen, event)
        gen.writeEndObject()
        gen.close()
        return sw.toString()
    }

    @Test
    fun `masks phone in MDC value`() {
        val provider = PiiMaskingMdcJsonProvider().apply {
            addIncludeMdcKeyName("userPhone")
        }
        val out = render(provider, mapOf("userPhone" to "+79991234567"))
        assertTrue(out.contains("\"userPhone\":\"+7***\""), out)
    }

    @Test
    fun `masks email in MDC value`() {
        val provider = PiiMaskingMdcJsonProvider().apply {
            addIncludeMdcKeyName("userEmail")
        }
        val out = render(provider, mapOf("userEmail" to "alice@example.com"))
        assertTrue(out.contains("a***@example.com"), out)
    }

    @Test
    fun `respects includeMdcKeyName allowlist`() {
        val provider = PiiMaskingMdcJsonProvider().apply {
            addIncludeMdcKeyName("userId")
        }
        val out = render(provider, mapOf("userId" to "u-1", "secret" to "+79991234567"))
        assertTrue(out.contains("\"userId\":\"u-1\""), out)
        assertFalse(out.contains("secret"), "non-allowed key should be skipped: $out")
    }

    @Test
    fun `non-PII values pass through unchanged`() {
        val provider = PiiMaskingMdcJsonProvider().apply {
            addIncludeMdcKeyName("requestId")
        }
        val out = render(provider, mapOf("requestId" to "req-abc-123"))
        assertTrue(out.contains("\"requestId\":\"req-abc-123\""), out)
    }
}
