package com.qleex.auth.registration

/**
 * Audit action constants for the two-stage registration flow. Kept as `const`
 * strings rather than an enum so that adding a new action does not perturb
 * V25 audit-chain enum-ordinal stability (chain hashes the action TEXT, not
 * an ordinal — but enum reorder risk avoided as policy).
 */
object AuditActions {
    const val REGISTRATION_PENDING_ISSUED = "REGISTRATION_PENDING_ISSUED"
    const val REGISTRATION_PENDING_COMPLETED = "REGISTRATION_PENDING_COMPLETED"
    const val REGISTRATION_PENDING_EXPIRED = "REGISTRATION_PENDING_EXPIRED"
}
