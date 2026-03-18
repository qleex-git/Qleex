package com.qleex.notifications.contact

object PiiMasker {
    fun maskEmail(email: String): String {
        val parts = email.split("@")
        if (parts.size != 2) return "***"
        val local = parts[0]
        val masked = if (local.length <= 2) "***" else "${local.first()}***"
        return "$masked@${parts[1]}"
    }

    fun maskPhone(phone: String): String {
        if (phone.length < 6) return "***"
        return "${phone.take(2)}***${phone.takeLast(4)}"
    }

    fun maskRecipient(recipient: String): String =
        if (recipient.contains("@")) maskEmail(recipient) else maskPhone(recipient)
}
