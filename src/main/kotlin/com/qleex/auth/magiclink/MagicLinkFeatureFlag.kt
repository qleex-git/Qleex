package com.qleex.auth.magiclink

import com.qleex.auth.StaffAudience
import com.qleex.common.exception.NotFoundException
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.auth.magic-link.enabled` gate, mirroring
 * [com.qleex.auth.PhoneAuthFeatureFlag].
 *
 * Magic-link is **CLIENT/MASTER only** — admin/support sub-sites are rejected with
 * a 404 (indistinguishable from globally-disabled, so scanners can't enumerate
 * "magic-link exists but is gated"). Staff authenticate via email-OTP / password.
 */
@Component
class MagicLinkFeatureFlag(private val properties: MagicLinkProperties) {

    val isEnabled: Boolean get() = properties.enabled

    fun isStaffSubdomain(host: String?): Boolean = StaffAudience.fromHost(host) != null

    /** Throws 404 when magic-link is OFF or the request hits an admin/support sub-site. */
    fun require(host: String? = null) {
        if (!properties.enabled || isStaffSubdomain(host)) {
            throw NotFoundException("Вход по ссылке недоступен")
        }
    }
}
