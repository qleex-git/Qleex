package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.enums.ClientGender
import java.time.LocalDate

/**
 * One parsed (not-yet-persisted) row from a master-uploaded client file (CSV/xlsx/vCard). The parser
 * is resilient: a bad phone/email/date degrades the single field (and is reported in [issues]) rather
 * than failing the whole import. A row is [usable] only if it carries at least an identifier
 * (a name or a valid phone) — name-only rows become STUB clients, phone rows become promotable ones.
 */
data class ParsedClientRow(
    val rowNumber: Int, // 1-based position among data rows (header excluded) — for "row N" UI messages
    val name: String?,
    val phoneRaw: String?, // as it appeared in the file (shown in the preview so the master recognizes it)
    val phoneE164: String?, // normalized +7…; null if absent or invalid (then [degraded] is true)
    val email: String?, // normalized; null if absent or invalid
    val birthday: LocalDate?,
    val note: String?,
    // T1.2 visit-history: the aggregate history a typical client export carries (one row per client).
    // On commit these become a single labelled imported_visit so last-visit + spend surface in the CRM.
    val lastVisitAt: LocalDate? = null,
    val spendKopecks: Long? = null, // total spent, kopecks
    val visitCount: Int? = null, // total visits (for the synthetic-visit label only)
    // Phase 2 — the rest of the client card. Stored on the master's client_note (V73), not on the
    // user: they are the MASTER's view of their client, not platform identity.
    val phoneExtraE164: String? = null, // second phone as a CRM attribute — never an auth identity
    val gender: ClientGender? = null,
    val discountPercent: Int? = null, // 0..100
    val cardNumber: String? = null,
    val tags: List<String> = emptyList(), // category/tag names, as spelled in the file
    /** Per-visit history only: the service performed at [lastVisitAt]. */
    val serviceName: String? = null,
    val degraded: Boolean, // a field failed validation but the row is still importable
    val issues: List<String>, // human-readable per-row problems (RU) for the preview
) {
    /** A row is importable only if it has a display name or a usable phone. */
    val usable: Boolean get() = !name.isNullOrBlank() || phoneE164 != null
}
