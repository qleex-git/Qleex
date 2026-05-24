package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

// Runtime gate for the phone-OTP auth surface. ON by default since 2026-05-24
// (post-legal-entity, post-SMS-aggregator). Scope is intentionally **client
// and master sub-sites only** — admin.* / support.* surfaces always return
// 404 even when this is true. See [PhoneAuthFeatureFlag] for the two
// enforcement layers (controller surface check + service role check).
//
// The frontend mirrors this via NEXT_PUBLIC_PHONE_AUTH_ENABLED; the backend
// value is the security boundary. Kill-switch via env var PHONE_AUTH_ENABLED=false.
// See docs/runbooks/phone-auth-toggle.md for the full toggle procedure.
@ConfigurationProperties(prefix = "app.auth.phone")
data class PhoneAuthProperties(
    val enabled: Boolean = true,
)
