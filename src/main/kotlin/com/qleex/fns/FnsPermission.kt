package com.qleex.fns

/**
 * Permission codes from §6 of the «Протокол информационного обмена ПП НПД»
 * (v0.28, FNS official spec). The platform requests a subset; the master
 * accepts (or rejects) in «Мой налог».
 *
 * For Qleex (electronic-platform partner, not a credit organisation), the
 * granted set is typically:
 *   - INCOME_REGISTRATION   issue чек on master's behalf when client pays
 *   - CANCEL_INCOME         cancel чеки issued by Qleex (refunds)
 *   - INCOME_LIST           read income history (audit/reconciliation)
 *   - INCOME_SUMMARY        read aggregated income (master dashboard widget)
 *   - TAXPAYER_UPDATE       update master's regions/activities (rare)
 *
 * PERMISSIONS_MGMT and CANCEL_ANY_INCOME are bank-only and not applicable
 * to platform partners.
 */
enum class FnsPermission {
    INCOME_REGISTRATION,
    CANCEL_INCOME,
    CANCEL_ANY_INCOME,
    INCOME_LIST,
    INCOME_SUMMARY,
    PAYMENT_INFORMATION,
    TAX_PAYMENT,
    TAXPAYER_UPDATE,
    PERMISSIONS_MGMT,
    ;

    companion object {
        /** Default request set for platform partners (excludes bank-only codes). */
        val DEFAULT_PLATFORM_REQUEST: Set<FnsPermission> = setOf(
            INCOME_REGISTRATION,
            CANCEL_INCOME,
            INCOME_LIST,
            INCOME_SUMMARY,
        )
    }
}
