package com.qleex.auth.sender

interface EmailSender {
    fun sendEmail(to: String, subject: String, body: String)
    fun sendEmail(to: String, subject: String, htmlBody: String, plainBody: String) {
        sendEmail(to, subject, htmlBody)
    }
}
