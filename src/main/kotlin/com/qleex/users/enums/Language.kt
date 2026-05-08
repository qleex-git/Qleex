package com.qleex.users.enums

import java.util.Locale

/**
 * User's preferred language for system-generated content (emails, push notifications, SMS).
 *
 * - `RU`  Russian — default for new users (primary market).
 * - `EN`  English — secondary, used by foreign clients booking in Russia and master profiles
 *         marketing internationally.
 *
 * Persisted on `users.preferred_language` (Flyway V36). The `EmailTemplateRenderer` reads this
 * field via `User`, converts to `java.util.Locale`, and passes it to Thymeleaf so message
 * bundles + localised partials resolve to the right copy.
 *
 * Adding a new language: extend the enum + add Flyway migration relaxing the CHECK constraint
 * on `users.preferred_language` + add `messages/email/email_<lang>.properties` +
 * `messages/email/legal_<lang>.properties`. Snapshot tests cover every (template × locale).
 */
enum class Language(val tag: String) {
    RU("ru"),
    EN("en"),
    ;

    fun toLocale(): Locale = Locale.forLanguageTag(tag)

    companion object {
        fun fromTag(tag: String): Language = entries.firstOrNull { it.tag == tag.lowercase() }
            ?: error("Unsupported language tag '$tag' — extend the enum + Flyway constraint to add it.")
    }
}
