package com.qleex.auth.sender

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode

object PhoneNormalizer {
    private const val SUPPORTED_PREFIX = "+7"

    fun normalize(raw: String): String {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isBlank()) throw BusinessRuleException(
            "Invalid phone number", ErrorCode.OTP_INVALID_IDENTIFIER,
        )

        // If input has explicit country code prefix that isn't +7, reject early
        if (trimmed.startsWith("+") && !trimmed.startsWith("+7")) {
            throw BusinessRuleException(
                "Only Russian phone numbers (+7) are supported", ErrorCode.OTP_INVALID_IDENTIFIER,
            )
        }

        val normalized = when {
            digits.length == 11 && digits.startsWith("8") -> "+7" + digits.drop(1)
            digits.length == 11 && digits.startsWith("7") -> "+" + digits
            digits.length == 10 -> "+7" + digits
            else -> throw BusinessRuleException(
                "Only Russian phone numbers (+7) are supported", ErrorCode.OTP_INVALID_IDENTIFIER,
            )
        }

        if (!normalized.startsWith(SUPPORTED_PREFIX) || normalized.length != 12) {
            throw BusinessRuleException(
                "Invalid phone number format", ErrorCode.OTP_INVALID_IDENTIFIER,
            )
        }
        return normalized
    }
}

object EmailNormalizer {
    fun normalize(raw: String): String {
        val trimmed = raw.trim().lowercase()
        if (!trimmed.contains("@") || trimmed.length < 5) {
            throw BusinessRuleException(
                "Invalid email address", ErrorCode.OTP_INVALID_IDENTIFIER,
            )
        }
        return trimmed
    }
}
