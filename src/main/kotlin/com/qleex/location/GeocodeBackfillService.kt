package com.qleex.location

import com.qleex.masters.MasterProfileService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.SalonService
import com.qleex.salons.repository.SalonRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service

enum class BackfillKind { MASTER, SALON, ALL }

/**
 * Outcome of one backfill invocation. `remaining` is the count of still-coordless
 * rows AFTER the run, so an operator can iterate `limit=N` until it reaches 0.
 *
 * Counters are disjoint per scanned row:
 *  - `resolved`  — DaData returned usable coordinates (spend happened).
 *  - `geocoded`  — coordinates were PERSISTED (always 0 in dryRun).
 *  - `noResult`  — DaData could not resolve the address.
 *  - `skipped`   — resolved but a concurrent write set coords first (not persisted).
 *  - `failed`    — an unexpected error on that row.
 */
data class GeocodeBackfillResult(
    val kind: String,
    val scanned: Int,
    val resolved: Int,
    val geocoded: Int,
    val noResult: Int,
    val skipped: Int,
    val failed: Int,
    val remaining: Long,
    val dryRun: Boolean,
    val note: String? = null,
)

/**
 * One-off bulk geocoder for existing master/salon rows that carry a typed
 * address but no coordinates (e.g. imported or hand-typed before geocoding
 * existed). Admin-triggered, default-off, explicitly gated.
 *
 * Safety properties:
 *  - **DaData call is OUTSIDE any DB transaction**; each successful result is
 *    persisted via the entity service's own short `@Transactional` method — no
 *    umbrella transaction holds a connection across HTTP calls.
 *  - **Budget-aware**: every call goes through [AddressGeocodingService] which
 *    enforces the shared Redis daily cap; an exhausted budget yields `noResult`.
 *  - **Rate-limited**: sleeps between rows per `backfillRatePerSecond`.
 *  - **Idempotent**: the `latitude IS NULL` query + the persist-time re-check
 *    mean a re-run only touches rows still missing coordinates.
 *  - **dryRun**: still calls DaData (so the operator can gauge hit-rate + spend)
 *    but persists nothing.
 */
@Service
class GeocodeBackfillService(
    private val props: AddressGeocodingProperties,
    private val geocoder: AddressGeocodingService,
    private val masterRepository: MasterProfileRepository,
    private val salonRepository: SalonRepository,
    private val masterProfileService: MasterProfileService,
    private val salonService: SalonService,
) {
    private val log = LoggerFactory.getLogger(GeocodeBackfillService::class.java)

    fun run(kind: BackfillKind, limit: Int, dryRun: Boolean): GeocodeBackfillResult {
        if (!props.isConfigured()) {
            return empty(kind, dryRun, "geocoding not configured (set app.geo.dadata.enabled + DADATA_TOKEN)")
        }
        if (!dryRun && !props.backfillEnabled) {
            return empty(kind, dryRun, "backfill disabled (app.geo.dadata.backfill-enabled=false); use dryRun=true to preview")
        }
        // The endpoint is SYNCHRONOUS — hard-cap the per-call work so a slow batch
        // can't run past the proxy read-timeout (~60s) and 502. Operators iterate.
        val cap = limit.coerceIn(1, minOf(props.backfillBatchSize, MAX_SYNC_ROWS))
        val sleepMs = if (props.backfillRatePerSecond > 0) (1000.0 / props.backfillRatePerSecond).toLong() else 0L

        val c = Counters()
        // ONE shared budget across master+salon so `kind=ALL` never exceeds `limit`
        // total DaData calls (the daily Redis cap is shared between the two pools).
        var budget = cap

        if (kind == BackfillKind.MASTER || kind == BackfillKind.ALL) {
            for (m in masterRepository.findCoordlessWithAddress(PageRequest.of(0, budget))) {
                if (budget <= 0) break
                val id = m.id ?: continue
                val addr = m.address?.takeIf { it.isNotBlank() } ?: continue
                budget--
                backfillRow(c, dryRun, addr, id, masterProfileService::applyBackfilledGeocode, "master")
                throttle(sleepMs)
            }
        }
        if ((kind == BackfillKind.SALON || kind == BackfillKind.ALL) && budget > 0) {
            for (s in salonRepository.findCoordlessWithAddress(PageRequest.of(0, budget))) {
                if (budget <= 0) break
                val id = s.id ?: continue
                val addr = s.address?.takeIf { it.isNotBlank() } ?: continue
                budget--
                backfillRow(c, dryRun, addr, id, salonService::applyBackfilledGeocode, "salon")
                throttle(sleepMs)
            }
        }

        // Single cache eviction AFTER the batch — never per-row (would blow the
        // whole catalog cache N times and trigger a miss storm mid-backfill).
        if (c.geocoded > 0) {
            if (kind == BackfillKind.MASTER || kind == BackfillKind.ALL) masterProfileService.evictCatalogCaches()
            if (kind == BackfillKind.SALON || kind == BackfillKind.ALL) salonService.evictPublicSalonCaches()
        }

        val note = if (limit > cap) "limit clamped to $cap (synchronous endpoint — iterate to process more)" else null
        log.info(
            "geocode-backfill kind={} dryRun={} scanned={} resolved={} geocoded={} noResult={} skipped={} failed={}",
            kind, dryRun, c.scanned, c.resolved, c.geocoded, c.noResult, c.skipped, c.failed,
        )
        return GeocodeBackfillResult(
            kind.name, c.scanned, c.resolved, c.geocoded, c.noResult, c.skipped, c.failed, remaining(kind), dryRun, note,
        )
    }

    private class Counters {
        var scanned = 0; var resolved = 0; var geocoded = 0; var noResult = 0; var skipped = 0; var failed = 0
    }

    /** Geocode one row (HTTP outside any tx), then persist via the entity service's own short tx. */
    private fun backfillRow(
        c: Counters,
        dryRun: Boolean,
        address: String,
        id: java.util.UUID,
        persist: (java.util.UUID, GeocodeResult) -> Boolean,
        label: String,
    ) {
        c.scanned++
        try {
            val r = geocoder.geocode(address)
            when {
                r == null -> c.noResult++
                dryRun -> c.resolved++ // resolved but intentionally NOT persisted
                else -> {
                    c.resolved++
                    if (persist(id, r)) c.geocoded++ else c.skipped++ // skipped = concurrent-write race
                }
            }
        } catch (e: Exception) {
            c.failed++
            log.warn("geocode-backfill {} {} failed: {}", label, id, e.javaClass.simpleName)
        }
    }

    private fun empty(kind: BackfillKind, dryRun: Boolean, note: String) =
        GeocodeBackfillResult(kind.name, 0, 0, 0, 0, 0, 0, remaining(kind), dryRun, note)

    private fun remaining(kind: BackfillKind): Long = when (kind) {
        BackfillKind.MASTER -> masterRepository.countCoordlessWithAddress()
        BackfillKind.SALON -> salonRepository.countCoordlessWithAddress()
        BackfillKind.ALL -> masterRepository.countCoordlessWithAddress() + salonRepository.countCoordlessWithAddress()
    }

    private fun throttle(ms: Long) {
        if (ms <= 0) return
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private companion object {
        /** Hard ceiling on rows per synchronous call so the request stays well
         *  under the proxy read-timeout even at the throttled rate. */
        const val MAX_SYNC_ROWS = 50
    }
}
