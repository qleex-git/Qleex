package com.qleex.packages

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Tier 2 #8 «Абонементы». The package model + booking redemption are already built; the ONLY way to
 * hold a package was the payment-gated online purchase, so with payments off the feature was dead.
 * This flag enables the rail-independent path: a master issues a package to a client they already
 * have (a cash/off-platform abonement), redeemable at booking via the existing BookingFundingResolver.
 * Default OFF; flip to make абонементы usable ahead of the payments rail.
 */
@ConfigurationProperties(prefix = "app.packages")
data class PackagesProperties(
    val manualIssueEnabled: Boolean = false,
)
