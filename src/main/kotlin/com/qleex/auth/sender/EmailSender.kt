package com.qleex.auth.sender

interface EmailSender {
    fun sendEmail(to: String, subject: String, body: String)
}
