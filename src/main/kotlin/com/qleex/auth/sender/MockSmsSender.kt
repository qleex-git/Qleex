package com.qleex.auth.sender

import com.qleex.security.LogSanitizer
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

@Component
@Profile("local", "test", "e2e")
class MockSmsSender : SmsSender {

    private val log = LoggerFactory.getLogger(MockSmsSender::class.java)

    override fun sendSms(phone: String, message: String) {
        log.info("[MockSMS] To: {}, Message: {}", phone, LogSanitizer.maskOtp(message))
    }
}
