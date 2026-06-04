package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.exception.BusinessRuleException

/**
 * Shared staff password validation rules (length, character classes, weak-list). Used by both
 * the admin-initiated set-password path and the self-service change-password path so the policy
 * can't drift between them.
 */
object StaffPasswordPolicy {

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
