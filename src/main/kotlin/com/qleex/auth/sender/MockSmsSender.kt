package com.qleex.auth.sender

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

@Component
class MockSmsSender : SmsSender {

    private val log = LoggerFactory.getLogger(MockSmsSender::class.java)

    override fun sendSms(phone: String, message: String) {
        log.info("[MockSMS] To: {}, Message: {}", phone, message)
    }
}
