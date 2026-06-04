package com.qleex.auth.staff

import com.qleex.common.security.HmacTokenService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Builds the [HmacTokenService] that signs/verifies the staff login step-1→step-2 pre-auth
 * token. The secret is DERIVED from the JWT secret via HMAC with a fixed purpose label, so:
 *  - it is cryptographically distinct from the JWT signing key (per-purpose isolation, per
 *    HmacTokenService's design note), and
 *  - it adds NO new production secret to provision/rotate.
 */
@Configuration
class StaffOtpTokenConfig {

    @Bean
    fun staffOtpPendingTokenService(
        @Value("\${app.jwt.secret}") jwtSecret: String,
        clock: Clock,
    ): HmacTokenService<StaffOtpPendingPayload> {
        val derived = deriveSecret(jwtSecret, "staff-otp-preauth-v1")
        return HmacTokenService(
            secret = derived,
            parser = StaffOtpPendingPayloadParser,
            clock = clock,
        )
    }

    private fun deriveSecret(base: String, label: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(base.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.getEncoder().encodeToString(mac.doFinal(label.toByteArray(Charsets.UTF_8)))
    }
}
