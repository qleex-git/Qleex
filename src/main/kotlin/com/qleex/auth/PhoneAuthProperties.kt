package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

// Runtime gate for the phone-OTP auth surface. OFF by default until the legal
// entity is registered and an SMS aggregator contract is signed. The frontend
// mirrors this via NEXT_PUBLIC_PHONE_AUTH_ENABLED; the backend value is the
// security boundary. Flip via env var PHONE_AUTH_ENABLED=true.
// See docs/runbooks/phone-auth-toggle.md for the full enable procedure.
@ConfigurationProperties(prefix = "app.auth.phone")
data class PhoneAuthProperties(
    val enabled: Boolean = false,
)
