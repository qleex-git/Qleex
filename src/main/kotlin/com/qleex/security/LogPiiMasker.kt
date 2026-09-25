package com.qleex.security

/**
 * 152-ФЗ. Маскирует PII (phone/email) в строках лога ПЕРЕД записью в appender.
 *
 * **Контракт**: best-effort. Маскируется типичный wire format:
 *  - Канонический RU phone `+79991234567` → `+7***`
 *  - С пробелами/дефисами/скобками `+7 999 123-45-67`, `+7(999)1234567` → `+7***`
 *  - Без + префикса `89991234567` / `79991234567` → `+7***`
 *  - `user@example.com` → `u***@example.com` (домен оставляем — он часто нужен для troubleshooting)
 *
 * **Не подменяет** [LogSanitizer.maskOtp] — OTP-маскинг применяется отдельно.
 *
 * **Известные ограничения**:
 *  - Международные номера НЕ из РФ (`+380...`, `+44...`) не маскируются — по плану хранить только RU.
 *  - Email с quoted local-part (`"a b"@example.com`) не покрывается (редкий wire format).
 *
 * **Производительность**: regex кешированы, masking применяется один раз на лог-event.
 * При нагрузке >10k log/sec можно отключить через `app.observability.log-pii-masking-enabled=false`.
 */
object LogPiiMasker {

    // RU phone в каноническом виде или с разделителями (пробелы/дефисы/скобки внутри номера).
    // Захватывает префикс (+7|8|7) и затем 10 цифр с допустимыми разделителями [\s\-()]*.
    // Word-boundary и capturing group обеспечивают точечное совпадение без пожирания соседнего текста.
    private val PHONE_RU = Regex(
        """(?:\+7|\b8|\b7)[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d[\s\-()]*\d\b"""
    )

    // Email: liberal regex с bounded length groups для защиты от backtracking на adversarial input
    // (например crafted User-Agent с длинной "domain"-частью без валидного TLD).
    // - local-part: ≤64 chars (RFC 5321 limit)
    // - domain: ≤253 chars total (RFC 1035 limit)
    // - TLD: 2-24 chars (длиннее — exotic, лучше пропустить чем backtrack)
    // Не покрывает quoted-local или IP-host — для них логирование редкое и риск низкий.
    private val EMAIL = Regex("""\b([A-Za-z0-9._%+\-]{1,64})@([A-Za-z0-9.\-]{1,253}\.[A-Za-z]{2,24})\b""")

    fun mask(message: String?): String? {
        if (message == null) return null
        if (message.isEmpty()) return message
        // Секреты вычищаются ПЕРВЫМИ: они не PII, но утечка дороже — см. [LogSecretMasker].
        var s = LogSecretMasker.mask(message)
        if (PHONE_RU.containsMatchIn(s)) {
            s = PHONE_RU.replace(s, "+7***")
        }
        if (s.contains('@')) {
            s = EMAIL.replace(s) { mr ->
                val local = mr.groupValues[1]
                val domain = mr.groupValues[2]
                val maskedLocal = if (local.length <= 2) "***" else "${local.first()}***"
                "$maskedLocal@$domain"
            }
        }
        return s
    }

    /**
     * [mask] for the logback hooks (JSON providers, `%piiMsg`). A throw there makes
     * logback drop the WHOLE event, so a masking failure (e.g. a regex blowing the
     * stack on a huge unbroken token) would silently eat an error log. Falling back
     * to the raw text is not an option either — that is exactly the PII leak the
     * masker exists to stop — so the event survives with its content redacted.
     */
    fun maskOrRedact(message: String?): String = maskOrRedact(message, ::mask)

    internal fun maskOrRedact(message: String?, masker: (String?) -> String?): String =
        try {
            masker(message) ?: ""
        } catch (e: Throwable) {
            // StackOverflowError is an Error, not an Exception — hence Throwable.
            "[redacted: PII masking failed (${e.javaClass.simpleName}), ${message?.length ?: 0} chars]"
        }
}
