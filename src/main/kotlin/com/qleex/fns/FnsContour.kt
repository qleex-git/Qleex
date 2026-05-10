package com.qleex.fns

/**
 * FNS НПД integration environments («контуры»).
 *
 * - **KTIR** — test/dev («Контур тестирования и разработки»). Free, no
 *   contract; partner cert issued after first email exchange with
 *   npd@nalog.ru. Used for development + the FNS check-list demo.
 *
 * - **KOE** — pilot («Контур опытной эксплуатации»). Optional, used when
 *   the partner needs limited prod-like usage before full rollout.
 *
 * - **KPE** — production («Контур промышленной эксплуатации»). Live FNS
 *   integration; partner cert is renewed annually.
 */
enum class FnsContour(val baseUrl: String) {
    KTIR("https://himself-ktr-api.nalog.ru:8090"),
    KOE("https://selfemployed-koe-map.nalog.ru"),
    KPE("https://apinpd.nalog.ru:4430"),
    ;

    /** SOAP integration service path (relative to baseUrl). */
    val integrationServicePath: String = "/ais3/smz/SmzIntegrationService"

    /** Auth-service path (relative to baseUrl). */
    val authServicePath: String = "/open-api/AuthService"
}
