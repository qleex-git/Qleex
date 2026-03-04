package com.qleex.bot

import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

object TelegramUpdatePoller {
    private val log = LoggerFactory.getLogger(TelegramUpdatePoller::class.java)
    private val activePollers = ConcurrentHashMap.newKeySet<String>()

    fun startPolling(threadName: String, botClient: TelegramBotClient, handler: TelegramUpdateHandler) {
        if (!botClient.isConfigured) {
            log.info("{}: bot token not set — polling disabled", threadName)
            return
        }

        if (!activePollers.add(threadName)) {
            log.warn("{}: already running — skipping duplicate start", threadName)
            return
        }

        val thread = Thread({
            var offset = 0L
            var backoffMs = 1_000L
            val maxBackoffMs = 60_000L

            log.info("{}: polling started", threadName)
            while (!Thread.currentThread().isInterrupted) {
                try {
                    val response = botClient.getUpdates(offset, timeout = 25)
                    if (response.ok) {
                        backoffMs = 1_000L
                        for (update in response.result) {
                            try {
                                handler.handle(update)
                            } catch (ex: Exception) {
                                log.error("{}: error handling update id={}: {}", threadName, update.updateId, ex.message, ex)
                            }
                            offset = update.updateId + 1
                        }
                    } else {
                        log.warn("{}: getUpdates returned ok=false, backing off {}ms", threadName, backoffMs)
                        Thread.sleep(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(maxBackoffMs)
                    }
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (ex: Exception) {
                    log.error("{}: polling error: {}. Retrying in {}ms...", threadName, ex.message, backoffMs)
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
