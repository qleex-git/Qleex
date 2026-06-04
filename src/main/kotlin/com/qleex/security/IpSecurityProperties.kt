package com.qleex.security

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.security")
data class IpSecurityProperties(
    /** CIDRs of trusted proxies. XFF is read only when remoteAddr is in this list. */
    val trustedProxies: List<String> = listOf(
        "127.0.0.1/32",
        "::1/128",
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "100.64.0.0/10",  // carrier-grade NAT (RFC 6598)
        "fc00::/7",       // IPv6 Unique Local
        "fe80::/10",      // IPv6 Link-local
    ),
    /**
     * CIDRs allowed to reach the admin/support hosts. Empty (default) = filter disabled. Roll out
     * LOG-ONLY first ([staffIpAllowlistEnforce]=false → audit `STAFF_IP_BLOCKED`, no 403) for ~1
     * week, then flip enforce on. Allowlist the corporate VPN egress, NOT personal/home IPs.
     */
    val staffIpAllowlist: List<String> = emptyList(),
    /** When true the allowlist is enforced (403); when false it's log-only. */
    val staffIpAllowlistEnforce: Boolean = false,
)
