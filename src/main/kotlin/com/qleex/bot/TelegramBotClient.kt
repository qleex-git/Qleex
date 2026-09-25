package com.qleex.bot

import com.qleex.bot.dto.TelegramUpdatesResponse
import com.qleex.common.http.jdkRequestFactory
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.retry.RetryRegistry
import java.time.Duration
import org.slf4j.LoggerFactory
import org.springframework.web.client.RestClient

/**
 * Telegram Bot API client.
 *
 * Resilience4j is wired programmatically (not via @CircuitBreaker
 * annotations) because the public send* methods deliberately swallow
 * exceptions — Telegram notifications are fire-and-forget; a failed
 * notification must not break the calling business flow. AOP's
 * @CircuitBreaker on a swallowed exception would never count
 * failures, so we wrap the inner HTTP call with a Decorators chain
 * that throws, then catch outside it. CB sees the failure; caller
 * sees a no-op.
 *
 * getUpdates() is the long-poll on the bot main thread — it throws
 * to let the poller back off. CB protects the poller from a
 * Telegram outage spinning the loop.
 */
class TelegramBotClient(
    private val botToken: String,
    cbRegistry: CircuitBreakerRegistry,
    bulkheadRegistry: BulkheadRegistry,
    retryRegistry: RetryRegistry,
    rateLimiterRegistry: RateLimiterRegistry,
) {
    companion object {
        const val MAX_MESSAGE_LENGTH = 4096
        const val INSTANCE_NAME = "telegram"
        const val RATE_LIMITER_NAME = "telegram-send"
    }

    private val log = LoggerFactory.getLogger(TelegramBotClient::class.java)

    private val circuitBreaker = cbRegistry.circuitBreaker(INSTANCE_NAME)
    private val bulkhead = bulkheadRegistry.bulkhead(INSTANCE_NAME)
    private val retry = retryRegistry.retry(INSTANCE_NAME)

    // F45: Telegram Bot API enforces ~30 messages/sec global per token. Configure
    // ~25/sec headroom in application.yml. Rate limiter is shared across both
    // bot instances (client + master) so each token has its own limiter; the
    // chat-level 1 msg/sec budget is left to Telegram's response (HTTP 429 +
    // retry_after) since per-chat shaping in-process would require chat-keyed
    // limiters that scale with the user base.
    private val rateLimiter = rateLimiterRegistry.rateLimiter(RATE_LIMITER_NAME)

    val isConfigured: Boolean get() = botToken.isNotBlank()

    private val client: RestClient by lazy {
        RestClient.builder()
            .baseUrl("https://api.telegram.org/bot$botToken")
            .requestFactory(
                jdkRequestFactory(connect = Duration.ofSeconds(5), read = Duration.ofSeconds(30))
            )
            .build()
    }

    private fun truncateMessage(text: String): String {
        if (text.length <= MAX_MESSAGE_LENGTH) return text
        log.debug("Truncating message from {} to {} chars", text.length, MAX_MESSAGE_LENGTH)
        return text.take(MAX_MESSAGE_LENGTH)
    }

    /**
     * Decorate a blocking supplier with bulkhead → CB → rate-limit → retry.
     * Order matters:
     *   - bulkhead outermost so we fast-fail on saturation without consuming a CB slot;
     *   - rate-limit between CB and retry so retries are themselves rate-limited
     *     (otherwise a transient 5xx burst could spike outbound rate above the cap);
     *   - retry innermost so it spins inside one CB slot, not across slots.
     *
     * `RequestNotPermitted` (rate-limit reject) is caught and bubbles up as the
     * usual `Exception` swallowed by send-site `try/catch`, recording the failure
     * via metrics. This is preferable to blocking the caller indefinitely.
     */
    private fun <T> protectedCall(action: () -> T): T =
        bulkhead.executeSupplier {
            circuitBreaker.executeSupplier {
                rateLimiter.executeSupplier {
                    retry.executeSupplier(action)
                }
            }
        }

    /**
     * Best-effort send: failures are logged, never thrown (most callers are
     * notifications). Returns whether the message was accepted, for callers whose
     * correctness depends on delivery (e.g. a login code).
     */
    fun sendMessage(chatId: Long, text: String): Boolean {
        if (!isConfigured) return false
        return try {
            protectedCall {
                client.post()
                    .uri("/sendMessage")
                    .body(mapOf("chat_id" to chatId, "text" to truncateMessage(text), "parse_mode" to "HTML"))
                    .retrieve()
                    .toBodilessEntity()
            }
            true
        } catch (ex: Exception) {
            log.warn("Failed to send Telegram message to chatId={}: {}", chatId, ex.message)
            false
        }
    }

    /**
     * Like [sendMessage] but explicitly removes any persistent reply keyboard
     * (Telegram does NOT treat an absent reply_markup as "remove" — a
     * `one_time_keyboard` can linger across devices/sessions otherwise).
     */
    fun sendMessageRemovingKeyboard(chatId: Long, text: String) {
        if (!isConfigured) return
        try {
            protectedCall {
                client.post()
                    .uri("/sendMessage")
                    .body(
                        mapOf(
                            "chat_id" to chatId,
                            "text" to truncateMessage(text),
                            "parse_mode" to "HTML",
                            "reply_markup" to mapOf("remove_keyboard" to true),
                        ),
                    )
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: Exception) {
            log.warn("Failed to send keyboard-removing message to chatId={}: {}", chatId, ex.message)
        }
    }

    fun sendMessageWithWebAppButton(chatId: Long, text: String, buttonText: String, webAppUrl: String) {
        if (!isConfigured) return
        try {
            val body = mapOf(
                "chat_id" to chatId,
                "text" to truncateMessage(text),
                "parse_mode" to "HTML",
                "reply_markup" to mapOf(
                    "inline_keyboard" to listOf(
                        listOf(mapOf("text" to buttonText, "web_app" to mapOf("url" to webAppUrl)))
                    )
                )
            )
            protectedCall {
                client.post()
                    .uri("/sendMessage")
                    .body(body)
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: Exception) {
            log.warn("Failed to send Telegram message with button to chatId={}: {}", chatId, ex.message)
        }
    }

    /**
     * Sends a message with a one-time reply keyboard whose single button has
     * `request_contact: true` — tapping it shares the user's OWN Telegram-verified
     * phone number (Telegram returns it in `message.contact`). Used for the
     * phone-binding / verification flow.
     */
    fun sendMessageWithContactButton(chatId: Long, text: String, buttonText: String) {
        if (!isConfigured) return
        try {
            val body = mapOf(
                "chat_id" to chatId,
                "text" to truncateMessage(text),
                "parse_mode" to "HTML",
                "reply_markup" to mapOf(
                    "keyboard" to listOf(
                        listOf(mapOf("text" to buttonText, "request_contact" to true)),
                    ),
                    "resize_keyboard" to true,
                    "one_time_keyboard" to true,
                ),
            )
            protectedCall {
                client.post()
                    .uri("/sendMessage")
                    .body(body)
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: Exception) {
            log.warn("Failed to send Telegram contact-button message to chatId={}: {}", chatId, ex.message)
        }
    }

    fun setChatMenuButton(chatId: Long, webAppUrl: String, text: String) {
        if (!isConfigured) return
        val normalizedUrl = webAppUrl.trim()
        val normalizedText = text.trim()
        if (normalizedUrl.isBlank() || normalizedText.isBlank()) return
        try {
            protectedCall {
                client.post()
                    .uri("/setChatMenuButton")
                    .body(mapOf(
                        "chat_id" to chatId,
                        "menu_button" to mapOf(
                            "type" to "web_app",
                            "text" to normalizedText,
                            "web_app" to mapOf("url" to normalizedUrl)
                        )
                    ))
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: Exception) {
            log.warn("Failed to setChatMenuButton for chatId={}, url={}: {}", chatId, normalizedUrl, ex.message)
        }
    }

    /**
     * Registers the bot's command menu (the "/" list shown in Telegram clients).
     * Idempotent — Telegram replaces the full set on each call. Call once on
     * startup. `commands` is (command, description) pairs (command without slash).
     */
    fun setMyCommands(commands: List<Pair<String, String>>) {
        if (!isConfigured) return
        try {
            protectedCall {
                client.post()
                    .uri("/setMyCommands")
                    .body(
                        mapOf(
                            "commands" to commands.map { (cmd, desc) ->
                                mapOf("command" to cmd, "description" to desc)
                            },
                        ),
                    )
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: Exception) {
            log.warn("Failed to setMyCommands: {}", ex.message)
        }
    }

    /**
     * Long-poll. Throws on failure — the poller (TelegramUpdatePoller)
     * has its own retry/back-off loop and is the right place to gate
     * the polling cadence.
     *
     * Resilience4j is intentionally NOT applied here:
     *   - slow-call-duration-threshold for the `telegram` CB is 5s,
     *     but a healthy long-poll holds the socket for `timeout`=25s.
     *     Every successful long-poll would count as a "slow call" and
     *     trip the CB on slow-call-rate within minutes of startup.
     *   - The bulkhead semaphore would be permanently held by the
     *     polling thread (concurrency = 1), starving any future need.
     *
     * If we ever want CB protection on the poll loop, give it a
     * separate instance name (`telegram-poll`) with
     * slow-call-duration > read timeout, OR put the CB in the poller
     * itself around its retry decision.
     */
    fun getUpdates(offset: Long, timeout: Int = 25): TelegramUpdatesResponse =
        client.get()
            .uri("/getUpdates?offset=$offset&timeout=$timeout&allowed_updates=[\"message\"]")
            .retrieve()
            .body(TelegramUpdatesResponse::class.java)
            ?: TelegramUpdatesResponse(ok = false)
}
