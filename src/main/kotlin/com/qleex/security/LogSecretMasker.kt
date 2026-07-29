package com.qleex.security

/**
 * Вычищает СЕКРЕТЫ из строк лога перед записью в appender. Вызывается из [LogPiiMasker.mask],
 * то есть применяется ко всем трём логбэк-провайдерам разом (console / JSON / MDC).
 *
 * Зачем (инцидент, аудит 2026-07-29): на проде каждые 60 секунд писалась ERROR-строка
 *
 * ```
 * polling error: I/O error on GET request for "https://api.telegram.org/bot<ТОКЕН>/getUpdates"
 * ```
 *
 * — токены ОБОИХ ботов лежали в логах открытым текстом (и уехали бы в Loki при включении
 * мониторинга). Токен бота даёт полный контроль над ним. Виноват не наш `log.error` сам по себе:
 * секрет пришёл внутри `ex.message`, который сформировал Spring RestClient. Поэтому чистить надо
 * на уровне appender-а, а не в месте вызова — иначе следующая библиотека сольёт его снова.
 *
 * **Контракт**: best-effort, идентификатор сохраняем, секрет режем (`bot123:***` — по id бота
 * troubleshooting возможен, по токену нет). Порядок применения важен: секреты вычищаются ДО
 * PII-маскирования, чтобы email внутри токена (теоретический) не помешал совпадению.
 *
 * **Производительность**: все regex скомпилированы один раз; перед заменой стоит дешёвый
 * `contains`-guard, поэтому на строках без секретов оверхед — один поиск подстроки.
 */
object LogSecretMasker {

    /** Telegram Bot API: `bot8658042296:AAEF…` в URL или в тексте. Id бота оставляем. */
    private val TELEGRAM_BOT_TOKEN = Regex("""(bot\d{5,})(:)[A-Za-z0-9_-]{20,}""")

    /** Голый токен BotFather вне URL: `8658042296:AAEF…`. */
    private val TELEGRAM_BARE_TOKEN = Regex("""\b(\d{8,12}):[A-Za-z0-9_-]{30,}\b""")

    /** `Authorization: Bearer <jwt|opaque>` и `Basic <base64>`. */
    private val AUTH_HEADER = Regex("""\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{8,}""", RegexOption.IGNORE_CASE)

    /** Yandex OAuth (`y0__…`) и IAM (`t1.…`) токены. */
    private val YANDEX_TOKEN = Regex("""\b(y0__|t1\.)[A-Za-z0-9._-]{10,}""")

    /** `?token=…`, `&api_key=…`, `secret=…`, `password=…` в URL и query-строках. */
    private val CREDENTIAL_PARAM =
        Regex("""\b(token|api[_-]?key|secret|password|passwd|pwd)=([^&\s"']+)""", RegexOption.IGNORE_CASE)

    fun mask(message: String): String {
        var s = message

        if (s.contains("bot", ignoreCase = true)) {
            s = TELEGRAM_BOT_TOKEN.replace(s, "$1$2***")
        }
        if (s.contains(':')) {
            s = TELEGRAM_BARE_TOKEN.replace(s, "$1:***")
        }
        if (s.contains("Bearer", ignoreCase = true) || s.contains("Basic", ignoreCase = true)) {
            s = AUTH_HEADER.replace(s) { "${it.groupValues[1]} ***" }
        }
        if (s.contains("y0__") || s.contains("t1.")) {
            s = YANDEX_TOKEN.replace(s, "$1***")
        }
        if (s.contains('=')) {
            s = CREDENTIAL_PARAM.replace(s) { "${it.groupValues[1]}=***" }
        }

        return s
    }
}
