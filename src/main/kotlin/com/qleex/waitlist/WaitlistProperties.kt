package com.qleex.waitlist

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.waitlist")
data class WaitlistProperties(
    val enabled: Boolean = true,
    @field:Positive val maxEntriesPerClient: Int = 10,
    val maxEntriesPerMasterServiceDate: Int = 50,
    @field:Positive val offerExpiryMinutes: Int = 60,
)
