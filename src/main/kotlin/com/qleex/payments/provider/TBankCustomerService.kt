package com.qleex.payments.provider

import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Lazy AddCustomer / GetCustomer management for T-Bank.
 * CustomerKey = user.id.toString() (UUID ≤36 chars).
 *
 * T-Bank AddCustomer is idempotent: returns success if CustomerKey already exists
 * (error code 7 = re-register → treated as success).
 */
class TBankCustomerService(
    private val props: TBankProperties,
    private val signer: TBankSigner,
    private val restClient: RestClient,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Local cache: known CustomerKeys already registered with T-Bank.
    // Avoids redundant AddCustomer calls. Cleared on app restart (safe — AddCustomer is idempotent).
    private val knownCustomers = ConcurrentHashMap.newKeySet<String>()

    /**
     * Ensures customer is registered with T-Bank.
     * Idempotent: T-Bank returns success if CustomerKey already exists.
     */
    fun ensureCustomer(userId: UUID) {
        val customerKey = userId.toString()
        if (customerKey in knownCustomers) return

        try {
            val params = mapOf<String, Any?>(
                "TerminalKey" to props.terminalKey,
                "CustomerKey" to customerKey,
            )
            val token = signer.sign(params)
            val body = params + ("Token" to token)

            @Suppress("UNCHECKED_CAST")
            val resp = restClient.post()
                .uri("/v2/AddCustomer")
                .body(body)
                .retrieve()
                .body(Map::class.java)!! as Map<String, Any?>

            val success = resp["Success"] as? Boolean ?: false
            val errorCode = resp["ErrorCode"]?.toString() ?: ""

            if (success || errorCode == "7") {
                // 7 = customer already exists (re-register) → success
                knownCustomers.add(customerKey)
                log.debug("T-Bank customer ensured: {}", customerKey.take(8))
            } else {
                log.warn(
                    "T-Bank AddCustomer failed: errorCode={}, message={}",
                    errorCode, resp["Message"],
                )
            }
        } catch (e: Exception) {
            log.warn("T-Bank AddCustomer error for user {}: {}", userId.toString().take(8), e.message)
            // Non-fatal: payment Init will still work without pre-registered customer
            // (T-Bank auto-creates customer on first payment with CustomerKey)
        }
    }
}
