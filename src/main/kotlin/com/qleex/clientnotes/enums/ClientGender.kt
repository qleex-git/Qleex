package com.qleex.clientnotes.enums

/**
 * Client gender as recorded on the master's client card. Only ever set from an imported file or by
 * the master — never inferred from a name, and never required.
 *
 * Deliberately two values: it exists because YCLIENTS / Altegio / Арника all export this field and a
 * migrating master expects it to survive, not as a platform-wide identity concept.
 */
enum class ClientGender {
    MALE,
    FEMALE,
    ;

    companion object {
        /** Parses the vendor spellings: `М`/`Ж`, `Муж`/`Жен`, `M`/`F`, `Male`/`Female`, `1`/`2`. */
        fun parse(raw: String?): ClientGender? {
            val v = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                v == "1" || v.startsWith("м") || v.startsWith("m") -> MALE
                v == "2" || v.startsWith("ж") || v.startsWith("f") || v.startsWith("w") -> FEMALE
                else -> null
            }
        }
    }
}
