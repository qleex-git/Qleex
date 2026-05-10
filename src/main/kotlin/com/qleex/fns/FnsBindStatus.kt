package com.qleex.fns

/**
 * Master's FNS НПД partner-binding lifecycle.
 *
 *   NOT_BOUND ──── master.declareTaxStatus(NPD) ────▶ NOT_BOUND
 *       │
 *       │  master clicks «Подключить «Мой налог»» on dashboard
 *       │  + platform calls FnsNpdPartnerService.requestBind(inn|phone, perms)
 *       ▼
 *     PENDING ──── master accepts in «Мой налог» ─────▶ BOUND
 *       │           (poller detects via FNS GetBindPartnerStatusRequest)
 *       │
 *       │  master rejects / FNS times out
 *       ▼
 *     FAILED  ─── retry intent ───▶ PENDING ▶ BOUND
 *
 *     BOUND  ──── master removes platform from «Мой налог» ────▶ REVOKED
 *                  (platform detects via GetNewlyUnboundTaxpayersRequest poll)
 */
enum class FnsBindStatus {
    /** No intent yet. */
    NOT_BOUND,

    /** Master initiated bind; request is in flight on FNS side. */
    PENDING,

    /** Active partnership. Platform can issue чеки on master's behalf. */
    BOUND,

    /** Master removed platform from «Мой налог» — partner permissions revoked. */
    REVOKED,

    /** FNS rejected the request OR retries exhausted. Master must retry intent. */
    FAILED,
}
