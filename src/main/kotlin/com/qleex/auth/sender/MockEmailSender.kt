package com.qleex.auth.sender

import com.qleex.security.LogSanitizer
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

@Component
@Profile("local", "test", "e2e")
class MockEmailSender : EmailSender {

    private val log = LoggerFactory.getLogger(MockEmailSender::class.java)

    override fun sendEmail(to: String, subject: String, body: String) {
        log.info("[MockEmail] To: {}, Subject: {}, Body: {}", to, subject, LogSanitizer.maskOtp(body))
    }
}
