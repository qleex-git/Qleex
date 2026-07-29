package com.qleex.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Пины к инциденту из аудита 2026-07-29: токены обоих Telegram-ботов писались в прод-лог
 * открытым текстом каждые 60 секунд, потому что секрет приезжал внутри `ex.message` от Spring
 * RestClient. Тест держит контракт на самой строке, которая утекала.
 */
class LogSecretMaskerTest {

    /** Синтетический токен той же формы, что и утекавший (не настоящий). */
    private val botToken = "8658042296:AAEF2Y-KHhhNm5n5uL2g5PlZf9Yhlbw8deE"

    @Test
    fun `вычищает токен бота из сообщения RestClient — точная строка инцидента`() {
        val leaked =
            """master-bot-poller: polling error: I/O error on GET request for """ +
                """"https://api.telegram.org/bot$botToken/getUpdates": HTTP connect timed out."""

        val masked = LogSecretMasker.mask(leaked)

        assertThat(masked).doesNotContain("AAEF2Y-KHhhNm5n5uL2g5PlZf9Yhlbw8deE")
        assertThat(masked).contains("bot8658042296:***")
        // Диагностическая часть обязана уцелеть — иначе маскирование ломает разбор инцидентов.
        assertThat(masked).contains("HTTP connect timed out")
        assertThat(masked).contains("master-bot-poller")
    }

    @Test
    fun `вычищает голый токен BotFather вне URL`() {
        val masked = LogSecretMasker.mask("configured token=$botToken for master bot")
        assertThat(masked).doesNotContain("AAEF2Y")
    }

    @Test
    fun `вычищает Authorization-заголовки`() {
        assertThat(LogSecretMasker.mask("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc.def"))
            .isEqualTo("Authorization: Bearer ***")
        assertThat(LogSecretMasker.mask("Authorization: Basic dXNlcjpwYXNzd29yZA=="))
            .isEqualTo("Authorization: Basic ***")
    }

    @Test
    fun `вычищает Yandex OAuth и IAM токены`() {
        assertThat(LogSecretMasker.mask("token: y0__wgBEPWF6qaq94ACGMHdEyDAxpLLF7vF8Hws"))
            .doesNotContain("wgBEPWF6qaq94")
        assertThat(LogSecretMasker.mask("iam t1.9euelZrPk5WVjZeSlJKclJKajJLKlp_9euel"))
            .doesNotContain("9euelZrPk5WVjZeSlJKclJKajJLKlp")
    }

    @Test
    fun `вычищает креды из query-строки, оставляя имя параметра`() {
        val masked = LogSecretMasker.mask("GET /api/x?api_key=SUPERSECRET123&page=2 failed")
        assertThat(masked).contains("api_key=***")
        assertThat(masked).contains("page=2")
        assertThat(masked).doesNotContain("SUPERSECRET123")
    }

    @Test
    fun `не трогает обычные сообщения`() {
        val plain = "booking 42 confirmed for master 7 at 2026-07-29T10:00Z"
        assertThat(LogSecretMasker.mask(plain)).isEqualTo(plain)
    }

    @Test
    fun `не ломает временные метки и id, похожие на токен по форме`() {
        val plain = "elapsed 00:00:12 for requestId=8658042296"
        assertThat(LogSecretMasker.mask(plain)).isEqualTo(plain)
    }

    @Test
    fun `подключён к общему маскеру логов — секрет не пройдёт через appender`() {
        val masked = LogPiiMasker.mask("GET https://api.telegram.org/bot$botToken/getUpdates")
        assertThat(masked).doesNotContain("AAEF2Y")
    }
}
