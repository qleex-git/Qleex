package com.qleex.payments.provider

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class YooKassaPaymentProviderPortTest {

    @Test
    fun `init throws when shopId is blank`() {
        assertThrows(IllegalStateException::class.java) {
            YooKassaPaymentProviderPort(YooKassaProperties(shopId = "", secretKey = "key"))
        }
    }

    @Test
    fun `init throws when secretKey is blank`() {
        assertThrows(IllegalStateException::class.java) {
            YooKassaPaymentProviderPort(YooKassaProperties(shopId = "shop", secretKey = ""))
        }
    }

    @Test
    fun `init succeeds with valid credentials`() {
        assertDoesNotThrow {
            YooKassaPaymentProviderPort(YooKassaProperties(shopId = "shop-123", secretKey = "live_key"))
        }
    }
}
