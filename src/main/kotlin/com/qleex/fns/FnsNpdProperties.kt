package com.qleex.fns

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Configuration for FNS НПД partner integration.
 *
 * @property contour       which FNS environment to talk to
 * @property partnerInn    Qleex's юр.лицо ИНН (registered as partner)
 * @property partnerKpp    Qleex's КПП
 * @property certPath      path to PKCS#12 keystore with FNS-issued transport
 *                         certificate. NULL = stub mode (returns "not configured"
 *                         for any partner-API call).
 * @property certPassword  PKCS#12 password
 * @property statusEndpoint URL of the public ИНН status endpoint
 *                         (statusnpd.nalog.ru/api/v1/tracker/taxpayer_status).
 *                         Public endpoint, no auth, 2 req/min/IP rate limit.
 * @property statusTimeoutMs HTTP timeout for the public status endpoint
 * @property bindIntentExpiryHours how long a PENDING bind request is kept
 *                         before declared FAILED if FNS hasn't confirmed.
 */
@ConfigurationProperties(prefix = "app.fns-npd")
data class FnsNpdProperties(
    val contour: FnsContour = FnsContour.KTIR,
    val partnerInn: String? = null,
    val partnerKpp: String? = null,
    val certPath: String? = null,
    val certPassword: String? = null,
    val statusEndpoint: String = "https://statusnpd.nalog.ru/api/v1/tracker/taxpayer_status",
    val statusTimeoutMs: Long = 10_000,
    val bindIntentExpiryHours: Long = 168, // 7 days — master has a week to confirm in «Мой налог»
) {
    /** True when the partner credentials are configured. */
    fun isPartnerCertConfigured(): Boolean = !certPath.isNullOrBlank() && !partnerInn.isNullOrBlank()
}
