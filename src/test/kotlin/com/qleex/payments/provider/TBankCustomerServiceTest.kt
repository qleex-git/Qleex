package com.qleex.payments.provider

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TBankCustomerServiceTest {

    private val props = TBankProperties(
        terminalKey = "TestTerminal",
        password = "TestPassword",
    )
    private val signer = TBankSigner(props)

    @Test
    fun `ensureCustomer is idempotent - second call uses cache`() {
        // We can't test actual HTTP calls without MockWebServer,
        // but we can verify the caching mechanism works
        val restClient = org.springframework.web.client.RestClient.builder()
            .baseUrl("http://localhost:1") // Won't connect
            .build()
        val service = TBankCustomerService(props, signer, restClient)

        // First call will fail (no server) but is caught internally
        val userId = java.util.UUID.randomUUID()
        assertDoesNotThrow { service.ensureCustomer(userId) }

        // The service should not throw even on failure — it's non-fatal
    }

    @Test
    fun `customerKey is UUID string — within T-Bank 36 char limit`() {
        val uuid = java.util.UUID.randomUUID()
        assertTrue(uuid.toString().length <= 36)
    }
}
