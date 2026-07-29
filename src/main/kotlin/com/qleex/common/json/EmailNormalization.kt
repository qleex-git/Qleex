package com.qleex.common.json

import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer

/**
 * Strips the invisible characters that ride along with an email address typed on a phone, then
 * hands the result to `@Email` validation.
 *
 * Why this exists (bug, 2026-07-27): a master could not register — the «Получить код» button on
 * master.qleex.com stayed disabled because a mobile keyboard suggestion had appended a trailing
 * space to an otherwise perfect address. qleex-web now cleans the value before it leaves the form
 * (`src/lib/email.ts`), but the browser is not the only client: the KMP mobile apps and any future
 * integration post JSON straight at this API, where `@Email` rejects a stray space with a 400 and
 * no actionable message. Normalising at the deserialization edge closes that whole class of bug
 * for every caller at once.
 *
 * Deliberately NOT lowercasing: the local part is case-sensitive per RFC 5321, and identity lookup
 * casing is owned by the auth layer, not by the wire format.
 */
object EmailNormalization {

    /** ASCII whitespace, NBSP, Mongolian vowel separator, the zero-width family, word-joiner, BOM. */
    private val INVISIBLE = Regex("[\\s\\u00A0\\u180E\\u200B-\\u200D\\u2060\\uFEFF]")

    private val MAILTO_PREFIX = Regex("^mailto:", RegexOption.IGNORE_CASE)

    fun normalize(raw: String): String = MAILTO_PREFIX.replace(INVISIBLE.replace(raw, ""), "")
}

/**
 * Jackson binding for [EmailNormalization]. Apply to every request-DTO field that carries an email
 * address:
 *
 * ```kotlin
 * @JsonDeserialize(using = NormalizedEmailDeserializer::class)
 * @field:Email
 * val email: String,
 * ```
 *
 * `NormalizedEmailDeserializerTest` pins the behaviour; `EmailDtoNormalizationTest` fails the build
 * if a new email-carrying DTO forgets the annotation.
 */
class NormalizedEmailDeserializer : ValueDeserializer<String>() {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): String =
        EmailNormalization.normalize(p.string ?: "")
}
