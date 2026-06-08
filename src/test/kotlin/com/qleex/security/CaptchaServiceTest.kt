package com.qleex.security

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class CaptchaServiceTest {

    private val turnstile = mock<TurnstileService>()
    private val yandex = mock<YandexSmartCaptchaService>()
    private val registry = SimpleMeterRegistry()

    private fun service(provider: CaptchaProvider) =
        CaptchaService(CaptchaProperties(provider), turnstile, yandex, registry)

    @Test
    fun `NONE returns true without delegating to any provider`() {
        assertTrue(service(CaptchaProvider.NONE).verify("tok", "1.2.3.4", "act"))
        verifyNoInteractions(turnstile, yandex)
    }

    @Test
    fun `YANDEX delegates to SmartCaptcha and returns its verdict`() {
        whenever(yandex.verify(any(), any(), any())).thenReturn(true)
        assertTrue(service(CaptchaProvider.YANDEX).verify("tok", "1.2.3.4", "act"))
        verify(yandex).verify("tok", "1.2.3.4", "act")
        verifyNoInteractions(turnstile)
    }

    @Test
    fun `TURNSTILE delegates to Turnstile and returns its verdict`() {
        whenever(turnstile.verify(any(), any(), any())).thenReturn(false)
        assertFalse(service(CaptchaProvider.TURNSTILE).verify("tok", null, "act"))
        verify(turnstile).verify("tok", null, "act")
        verifyNoInteractions(yandex)
    }
}

class YandexSmartCaptchaServiceTest {

    private val service = YandexSmartCaptchaService(
        YandexSmartCaptchaProperties(serverKey = "ysc2_test"),
        SimpleMeterRegistry(),
    )

    @Test
    fun `blank or null token is rejected without a network call`() {
        assertFalse(service.verify(null, "1.2.3.4", "act"))
        assertFalse(service.verify("", "1.2.3.4", "act"))
        assertFalse(service.verify("   ", "1.2.3.4", "act"))
    }
}
