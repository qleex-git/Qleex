package com.qleex.masters

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * T1.5 recurring breaks. Default OFF (dark-launch): when disabled the controller 404s and
 * RecurringBreakService.expandSlices returns empty, so existing rules (if any) are inert and no slot
 * path is affected. Flip app.scheduling.recurring-breaks.enabled=true to activate.
 */
@ConfigurationProperties(prefix = "app.scheduling.recurring-breaks")
data class RecurringBreakProperties(
    val enabled: Boolean = false,
)
