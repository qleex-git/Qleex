package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WebPushStartupValidatorTest {

    private fun validator(publicKey: String, privateKey: String): WebPushStartupValidator {
        val props = WebPushProperties(
            enabled = true,
            web = WebPushProperties.WebConfig(enabled = true, publicKey = publicKey, privateKey = privateKey),
        )
        return WebPushStartupValidator(VapidKeyService(props))
    }

    @Test
    fun `boots when the VAPID keypair is valid`() {
        val k = VapidKeys.generate()
        assertDoesNotThrow { validator(k.x509PublicKey, k.pkcs8PrivateKey).validate() }
    }

    @Test
    fun `refuses to boot when keys are blank`() {
        assertThrows(IllegalStateException::class.java) { validator("", "").validate() }
    }

    @Test
    fun `refuses to boot when keys are malformed`() {
        assertThrows(IllegalStateException::class.java) { validator("not-a-key", "nope").validate() }
    }
}
