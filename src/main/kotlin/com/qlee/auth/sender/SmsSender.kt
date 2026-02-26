package com.qlee.auth.sender

interface SmsSender {
    fun sendSms(phone: String, message: String)
}
