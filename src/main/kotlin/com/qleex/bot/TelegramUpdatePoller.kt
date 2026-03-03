package com.qleex.bot

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class TelegramUpdatePoller {

    private val log = LoggerFactory.getLogger(TelegramUpdatePoller::class.java)

    @Bean
    fun telegramPollerRunner(
        telegramBotClient: TelegramBotClient,
        telegramUpdateHandler: TelegramUpdateHandler,
    ) = ApplicationRunner {
        if (!telegramBotClient.isConfigured) {
            log.warn("TELEGRAM_BOT_TOKEN is not set — bot polling disabled")
            return@ApplicationRunner
        }

        val thread = Thread({
            var offset = 0L
            log.info("Telegram bot polling started")
            while (!Thread.currentThread().isInterrupted) {
                try {
                    val response = telegramBotClient.getUpdates(offset, timeout = 25)
                    if (response.ok) {
                        for (update in response.result) {
                            try {
                                telegramUpdateHandler.handle(update)
                            } catch (ex: Exception) {
                                log.error("Error handling update id={}: {}", update.updateId, ex.message, ex)
                            }
                            offset = update.updateId + 1
                        }
                    } else {
                        Thread.sleep(5_000)
                    }
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (ex: Exception) {
                    log.error("Polling error: {}. Retrying in 10s...", ex.message)
                    try {
                        Thread.sleep(10_000)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
            log.info("Telegram bot polling stopped")
        }, "telegram-poller")

        thread.isDaemon = true
        thread.start()
    }
}
