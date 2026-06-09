package com.qleex.integration

import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired

class OtpRateLimitIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var otpCodeService: OtpCodeService

    @Test
    fun `3 OTP requests succeed and 4th throws BusinessRuleException`() {
        val phone = "+79991111111"

        // First 3 requests succeed
        repeat(3) { i ->
            val issue = otpCodeService.generate(phone, OtpType.PHONE)
            assertNotNull(issue.code, "OTP request ${i + 1} should succeed")
        }

        // 4th request exceeds rate limit
        val exception = assertThrows<BusinessRuleException> {
            otpCodeService.generate(phone, OtpType.PHONE)
        }
        assert(exception.message == "Слишком много запросов кода")
    }

    @Test
    fun `rate limit is per identifier`() {
        val phone1 = "+79991111112"
        val phone2 = "+79991111113"

        // Exhaust rate limit for phone1
        repeat(3) {
            otpCodeService.generate(phone1, OtpType.PHONE)
        }

        // Exhaust rate limit for phone2
        repeat(3) {
            otpCodeService.generate(phone2, OtpType.PHONE)
        }

        // Both should now be rate-limited independently
        assertThrows<BusinessRuleException> {
            otpCodeService.generate(phone1, OtpType.PHONE)
        }
        assertThrows<BusinessRuleException> {
            otpCodeService.generate(phone2, OtpType.PHONE)
        }
    }

    @Test
    fun `rate limit is per type`() {
        val identifier = "user@test.com"

        // Exhaust rate limit for EMAIL type
        repeat(3) {
            otpCodeService.generate(identifier, OtpType.EMAIL)
        }

        // 4th EMAIL request should fail
        assertThrows<BusinessRuleException> {
            otpCodeService.generate(identifier, OtpType.EMAIL)
        }

        // PHONE type for the same identifier should still work
        assertDoesNotThrow {
            otpCodeService.generate(identifier, OtpType.PHONE)
        }
    }
}
