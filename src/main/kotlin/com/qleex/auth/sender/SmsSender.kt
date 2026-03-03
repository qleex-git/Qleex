package com.qleex.auth.sender

interface SmsSender {
    fun sendSms(phone: String, message: String)
}
