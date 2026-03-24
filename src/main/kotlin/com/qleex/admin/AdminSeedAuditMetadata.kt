package com.qleex.admin

/** Typed audit metadata for admin bootstrap — stronger contract than ad hoc Map. */
data class AdminSeedAuditMetadata(
    val outcome: String,
    val phone: String? = null,
    val email: String? = null,
    val previousRole: String? = null,
    val provider: String? = null,
    val reason: String? = null,
)
