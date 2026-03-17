package com.qleex.payments.provider

import org.slf4j.LoggerFactory
import java.security.MessageDigest

/**
 * T-Bank Token signing for outgoing requests and incoming webhook notification verification.
 *
 * Algorithm (same for requests and notifications):
 * 1. Collect all root-level params (exclude Token, Receipt, DATA, Shops, nested objects/arrays)
 * 2. Add {"Password": "<value>"}
 * 3. Sort by key alphabetically
 * 4. Concatenate only values in sort order
 * 5. SHA-256 (UTF-8) → hex lowercase
 */
class TBankSigner(private val props: TBankProperties) {

    private val log = LoggerFactory.getLogger(javaClass)

    init {
        check(props.terminalKey.isNotBlank()) { "TBANK_TERMINAL_KEY must be configured" }
        check(props.password.isNotBlank()) { "TBANK_PASSWORD must be configured" }
        check(props.terminalKey.length <= 20) { "TerminalKey max 20 chars" }
    }

    companion object {
        private val EXCLUDED_KEYS = setOf("Token", "Receipt", "DATA", "Data", "Shops")
    }

    /**
     * Sign outgoing request parameters. Adds Token field to the map.
     * @param params root-level params (without Token, Password)
     * @return Token string to include in request body
     */
    fun sign(params: Map<String, Any?>): String = computeToken(params)

    /**
     * Verify incoming notification Token.
     * @param params all notification fields including Token
     * @return true if Token matches computed signature
     */
    fun verifyNotification(params: Map<String, Any?>): Boolean {
        val receivedToken = params["Token"]?.toString() ?: return false
        val computed = computeToken(params)
        val valid = receivedToken.equals(computed, ignoreCase = true)
        if (!valid) {
            log.warn(
                "T-Bank notification Token mismatch for TerminalKey={}***",
                props.terminalKey.take(4),
            )
        }
        return valid
    }

    private fun computeToken(params: Map<String, Any?>): String {
        val filtered = params.filterKeys { it !in EXCLUDED_KEYS && it != "Token" }
            .filterValues { it != null && it !is Map<*, *> && it !is List<*> }

        val withPassword = filtered + ("Password" to props.password)

        val sorted = withPassword.entries.sortedBy { it.key }
        val concatenated = sorted.joinToString("") { it.value.toString() }

        return sha256Hex(concatenated)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(input.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
