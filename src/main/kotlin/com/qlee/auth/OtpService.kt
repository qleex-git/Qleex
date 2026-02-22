package com.qlee.auth

import org.springframework.stereotype.Service

@Service
class OtpService {

    fun sendOtp(phone: String) {
        // TODO: интегрировать SMS-провайдер
        // MVP: код всегда "0000"
    }

    fun verifyOtp(phone: String, code: String): Boolean {
        // MVP: принимаем только "0000"
        return code == "0000"
    }
}
