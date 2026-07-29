package com.qleex.bot

import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

object TelegramUpdatePoller {
    private val log = LoggerFactory.getLogger(TelegramUpdatePoller::class.java)
    private val activePollers = ConcurrentHashMap.newKeySet<String>()

    /**
     * Каждая N-я подряд идущая ошибка опроса логируется на ERROR, остальные — на DEBUG.
     * При максимальном backoff в 60с это примерно одна строка в час на бота: достаточно, чтобы
     * длительная недоступность была видна, и мало, чтобы засорять лог (см. аудит 2026-07-29).
     */
    private const val FAILURE_LOG_EVERY_NTH = 60L

    /**
     * F50: Telegram retains `getUpdates` updates for ~24h. After a JVM restart
     * with an in-memory `offset = 0`, the poller would re-fetch every buffered
     * update — replaying `/start` commands, link tokens, login OTP delivery,
     * etc. This callback persists each new offset so the next process boot
     * resumes from the last acknowledged update. Default no-op is safe for
     * tests / single-pod dev where replay risk is bounded.
     */
    fun interface OffsetStore {
        fun load(threadName: String): Long
        fun save(threadName: String, offset: Long) {}
    }

    private object NoOpOffsetStore : OffsetStore {
        override fun load(threadName: String): Long = 0L
    }

    /**
     * Cross-instance leader gate (F46). Telegram's `getUpdates` is a competing-
     * consumer protocol with no locking — two pods polling the same bot token
     * race for updates and silently drop the loser's batches. The default
     * `{ true }` preserves single-instance behaviour for tests / single-pod
     * dev. Production should pass a Redis-backed predicate that gates polling
     * on a distributed lock; see `BotPollerLeaderElection`.
     */
    fun startPolling(
        threadName: String,
        botClient: TelegramBotClient,
        handler: TelegramUpdateHandler,
        isLeader: () -> Boolean = { true },
        offsetStore: OffsetStore = NoOpOffsetStore,
    ) {
        if (!botClient.isConfigured) {
            log.info("{}: bot token not set — polling disabled", threadName)
            return
        }

        if (!activePollers.add(threadName)) {
            log.warn("{}: already running — skipping duplicate start", threadName)
            return
        }

        val thread = Thread({
            var offset = runCatching { offsetStore.load(threadName) }.getOrElse {
                log.warn("{}: offsetStore.load failed: {} — starting from 0", threadName, it.message)
                0L
            }
            var backoffMs = 1_000L
            val maxBackoffMs = 60_000L
            val standbyMs = 15_000L

            log.info("{}: polling started (offset={})", threadName, offset)
            var commandsRegistered = false
            // Аудит 2026-07-29: api.telegram.org недоступен из РФ, поэтому КАЖДЫЙ цикл падал по
            // таймауту и писал ERROR — ~2900 строк в сутки на двух ботов, в которых тонули
            // настоящие ошибки. Backoff уже стоял (до 60с), но уровень лога был постоянным.
            // Теперь: первая ошибка — ERROR, дальше подряд идущие однотипные — DEBUG, и раз в
            // [failureLogEveryNth] циклов сводка. Восстановление логируется явно.
            var consecutiveFailures = 0L
            while (!Thread.currentThread().isInterrupted) {
                if (!isLeader()) {
                    // Not the leader for this bot token. Sleep briefly and re-check.
                    // Avoids racing with the leader pod for getUpdates and the
                    // resulting silent update loss documented in F46.
                    try {
                        Thread.sleep(standbyMs)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    continue
                }
                if (!commandsRegistered) {
                    // Register the "/" command menu once, only as the leader (best-effort;
                    // the bot client swallows transport errors). Idempotent at Telegram.
                    runCatching { handler.registerBotCommands() }
                        .onFailure { log.warn("{}: registerBotCommands failed: {}", threadName, it.message) }
                    commandsRegistered = true
                }
                try {
                    val response = botClient.getUpdates(offset, timeout = 25)
                    if (response.ok) {
                        if (consecutiveFailures > 0) {
                            log.info("{}: polling recovered after {} consecutive failures", threadName, consecutiveFailures)
                            consecutiveFailures = 0
                        }
                        backoffMs = 1_000L
                        for (update in response.result) {
                            try {
                                handler.handle(update)
                            } catch (ex: Exception) {
                                log.error("{}: error handling update id={}: {}", threadName, update.updateId, ex.message, ex)
                            }
                            offset = update.updateId + 1
                            // F50: persist offset after each handled update so a crash
                            // mid-batch only loses unacked updates, not the entire window.
                            runCatching { offsetStore.save(threadName, offset) }
                                .onFailure { log.warn("{}: offsetStore.save failed: {}", threadName, it.message) }
                        }
                    } else {
                        // F56: surface error_code/description from the typed
                        // response so 401 (revoked token), 404 (bot deleted),
                        // and 429 (retry_after) are diagnosable in logs
                        // instead of an opaque "ok=false". For 429 we also
                        // honour `retry_after` (capped at maxBackoffMs) so
                        // we don't double-back-off and miss real updates.
                        val retryAfterMs = response.parameters?.retryAfter
                            ?.toLong()
                            ?.times(1_000L)
                            ?.coerceIn(1_000L, maxBackoffMs)
                        val sleepMs = retryAfterMs ?: backoffMs
                        log.warn(
                            "{}: getUpdates ok=false (code={}, description={}), backing off {}ms",
                            threadName, response.errorCode, response.description, sleepMs,
                        )
                        Thread.sleep(sleepMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
                    }
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (ex: Exception) {
                    consecutiveFailures++
                    val summarise = consecutiveFailures == 1L || consecutiveFailures % FAILURE_LOG_EVERY_NTH == 0L
                    if (summarise) {
                        log.error(
                            "{}: polling error ({} consecutive): {}. Retrying in {}ms...",
                            threadName, consecutiveFailures, ex.message, backoffMs,
                        )
                    } else {
                        log.debug("{}: polling error ({} consecutive): {}", threadName, consecutiveFailures, ex.message)
                    }
                    try {
                        Thread.sleep(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
            activePollers.remove(threadName)
            log.info("{}: polling stopped", threadName)
        }, threadName)

        thread.isDaemon = true
        thread.start()
    }

    /** Visible for testing — reset active pollers set */
    internal fun resetForTest() {
        activePollers.clear()
    }
}
