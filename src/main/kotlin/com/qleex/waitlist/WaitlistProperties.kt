package com.qleex.waitlist

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.waitlist")
data class WaitlistProperties(
    val enabled: Boolean = true,
    val maxEntriesPerClient: Int = 10,
    val maxEntriesPerMasterServiceDate: Int = 50,
    val offerExpiryMinutes: Int = 60,
)
