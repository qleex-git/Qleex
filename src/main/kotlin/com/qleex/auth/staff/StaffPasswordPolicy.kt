package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.exception.BusinessRuleException

/**
 * Shared staff password validation rules (length, character classes, weak-list). Used by both
 * the admin-initiated set-password path and the self-service change-password path so the policy
 * can't drift between them.
 */
object StaffPasswordPolicy {

    private val secureRandom = java.security.SecureRandom()
    private const val LOWER = "abcdefghijkmnpqrstuvwxyz"
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val DIGITS = "23456789"
    private const val SPECIAL = "!@#%^&*-_+="

    /**
     * Generate a 16-char temporary password guaranteed to satisfy [validate] (≥1 lower, upper,
     * digit, special; no ambiguous chars). For invited/seeded staff — must be changed on first
     * login (User.mustChangePassword).
     */
    fun generateTemporary(): String {
        val all = LOWER + UPPER + DIGITS + SPECIAL
        val chars = mutableListOf(
            LOWER[secureRandom.nextInt(LOWER.length)],
            UPPER[secureRandom.nextInt(UPPER.length)],
            DIGITS[secureRandom.nextInt(DIGITS.length)],
            SPECIAL[secureRandom.nextInt(SPECIAL.length)],
        )
        repeat(12) { chars.add(all[secureRandom.nextInt(all.length)]) }
        for (i in chars.indices.reversed()) {
            val j = secureRandom.nextInt(i + 1)
            val t = chars[i]; chars[i] = chars[j]; chars[j] = t
        }
        return chars.joinToString("")
    }

    private val COMMON_WEAK_PASSWORDS = setOf(
        "password123!", "admin12345!", "qwerty12345!", "letmein12345!",
        "welcome12345!", "123456789abc!", "password1234!", "admin1234567!",
    )

    /** Throws [BusinessRuleException] (Russian message) on any rule violation. */
    fun validate(rawPassword: String, props: StaffAuthProperties) {
        val length = rawPassword.length
        if (length < props.passwordMinLength || length > props.passwordMaxLength) {
            throw BusinessRuleException(
                "Пароль должен быть от ${props.passwordMinLength} до ${props.passwordMaxLength} символов",
            )
        }
        if (!rawPassword.any { it.isDigit() } || !rawPassword.any { it.isLetter() }) {
            throw BusinessRuleException("Пароль должен содержать буквы и цифры")
        }
        if (!rawPassword.any { !it.isLetterOrDigit() }) {
            throw BusinessRuleException("Пароль должен содержать хотя бы один спецсимвол")
        }
        if (rawPassword.lowercase() in COMMON_WEAK_PASSWORDS) {
            throw BusinessRuleException("Этот пароль слишком распространён, выберите другой")
        }
    }
}
