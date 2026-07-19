package com.qleex.notifications.push.transport

import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.transport.apns.ApnsTokenProvider
import com.qleex.notifications.push.transport.fcm.FcmTokenProvider
import com.qleex.notifications.push.transport.hms.HmsTokenProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

class NativePushHealthIndicatorTest {
    private val clock = Clock.fixed(Instant.parse("2026-07-05T10:00:00Z"), ZoneId.of("UTC"))

    private fun validP8(): String {
        val kp = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        return "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) +
            "\n-----END PRIVATE KEY-----"
    }

    private fun props(privateKey: String) = WebPushProperties(
        native = WebPushProperties.NativeConfig(
            enabled = true,
            apns = WebPushProperties.ApnsConfig(
                enabled = true, teamId = "T", keyId = "K", bundleId = "com.qleex.ios", privateKey = privateKey,
            ),
        ),
    )

    private fun indicatorFor(props: WebPushProperties): NativePushHealthIndicator {
        val apns = mock<ObjectProvider<ApnsTokenProvider>>()
        whenever(apns.getObject()).thenReturn(ApnsTokenProvider(props, clock))
        // fcm/hms are disabled in these props, so their providers are never dereferenced.
        return NativePushHealthIndicator(props, apns, mock<ObjectProvider<FcmTokenProvider>>(), mock<ObjectProvider<HmsTokenProvider>>())
    }

    @Test
    fun `UP when the apns credential is valid`() {
        val health = indicatorFor(props(validP8())).health()
        assertEquals("UP", health.status.code)
        assertEquals("OK", health.details["apns"])
    }

    @Test
    fun `DOWN (app stays up) when the apns key is malformed`() {
        val badPem = "-----BEGIN PRIVATE KEY-----\nnotbase64!!!\n-----END PRIVATE KEY-----"
        val health = indicatorFor(props(badPem)).health()
        assertEquals("DOWN", health.status.code)
        assertTrue(health.details["apns"].toString().startsWith("INVALID"))
    }
}
