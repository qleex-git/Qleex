package com.qleex.masters

import com.qleex.bookings.BatchSlotAvailabilityService
import com.qleex.bookings.MasterSlotProbe
import com.qleex.bookings.NextSlotService
import com.qleex.bookings.SlotEngine
import com.qleex.bookings.cyclicScheduleOrNull
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.SlotType
import com.qleex.common.exception.NotFoundException
import com.qleex.location.LandmarkService
import com.qleex.location.MasterPrivacyProjection
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.dto.MasterCatalogPage
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.dto.MasterProfileSummaryDto
import com.qleex.masters.dto.MasterServiceDto
import com.qleex.masters.dto.ServiceVariantDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterSearchProjection
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.ServiceVariantRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Public, read-only master catalog: search, listing, profile by ID/slug.
 *
 * All methods are safe for unauthenticated callers.
 */
@Service
class MasterCatalogService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val nextSlotService: NextSlotService,
    private val intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository,
    private val slugHistoryRepository: MasterSlugHistoryRepository,
    private val masterProfileService: MasterProfileService,
    private val landmarkService: LandmarkService,
    private val batchSlotAvailabilityService: BatchSlotAvailabilityService,
    private val slotEngine: SlotEngine,
    private val availabilityFlag: MasterAvailabilityFeatureFlag,
    private val meterRegistry: MeterRegistry,
    private val catalogProperties: MasterCatalogProperties,
    private val clock: Clock,
    // Trailing-default (Spring injects the @Component; positional test constructions ending at clock
    // stay valid). The single visibility predicate shared by detail / slots / next-slot / availability.
    private val masterVisibilityPolicy: MasterVisibilityPolicy = MasterVisibilityPolicy(catalogProperties),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Observability: masters publicly visible under the current tax policy. Cached
    // (NOT a COUNT(*) on every scrape) — primed at startup + refreshed every 60s.
    private val catalogCount = java.util.concurrent.atomic.AtomicLong(0)

    init {
        io.micrometer.core.instrument.Gauge
            .builder("masters_public_catalog_count", catalogCount) { it.get().toDouble() }
            .description("Active masters visible in the public catalog under the current tax-visibility policy")
            .register(meterRegistry)
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent::class)
    @org.springframework.scheduling.annotation.Scheduled(fixedRate = 60_000)
    fun refreshCatalogCount() {
        // Never let a transient DB blip propagate out of the startup event / scheduler
        // — the gauge just keeps its last value until the next tick.
        try {
            catalogCount.set(
                if (catalogProperties.requireTaxDeclaration) {
                    masterProfileRepository.countByIsActiveTrueAndTaxStatusNotAndModerationStatusAndUser_Status(
                        com.qleex.masters.enums.TaxStatus.NOT_SET,
                        com.qleex.masters.enums.MasterModerationStatus.APPROVED,
                        com.qleex.users.enums.UserStatus.ACTIVE,
                    )
                } else {
                    masterProfileRepository.countByIsActiveTrueAndModerationStatusAndUser_Status(
                        com.qleex.masters.enums.MasterModerationStatus.APPROVED,
                        com.qleex.users.enums.UserStatus.ACTIVE,
                    )
                },
            )
        } catch (e: Exception) {
            log.warn("catalog count refresh failed: {}", e.message)
        }
    }

    fun countActiveMastersInCity(cityName: String): Long =
        masterProfileRepository.countByIsActiveTrueAndCityIgnoreCaseAndModerationStatusAndUser_Status(
            cityName,
            com.qleex.masters.enums.MasterModerationStatus.APPROVED,
            com.qleex.users.enums.UserStatus.ACTIVE,
        )

    /**
     * Public catalog listing. Privacy: per-row, if the viewer is not the
     * owner and the row is GENERALIZED, coordinates are snapped to ~300m
     * and `shortAddress` falls back to landmark/city. `distanceKm` is
     * always computed from exact coords (anonymous distance is OK, exact
     * address is not — Airbnb pattern).
     *
     * Cache is keyed by filters only (not viewer) because the *anonymous*
     * projection is identical for every non-owner.
     */
    @Cacheable("masters-list", key = "T(String).valueOf(#filters.q ?: '') + ':' + #filters.sort.name() + ':' + T(String).valueOf(#filters.city ?: 'all') + ':' + T(String).valueOf(#filters.salonId ?: 'none') + ':' + T(String).valueOf(#filters.category?.name() ?: 'all') + ':' + T(String).valueOf(#filters.priceMinKopecks ?: 'none') + ':' + T(String).valueOf(#filters.priceMaxKopecks ?: 'none') + ':' + T(String).valueOf(#filters.minRating ?: 'none') + ':' + #filters.availableToday + ':' + T(String).valueOf(#filters.today ?: 'none') + ':' + T(String).valueOf(#filters.latitude != null ? T(Math).round(#filters.latitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.longitude != null ? T(Math).round(#filters.longitude * 1000) : 'none') + ':' + T(String).valueOf(#filters.radiusKm ?: 'none') + ':' + T(String).valueOf(#filters.specialization ?: 'none') + ':' + #filters.tiered + ':' + T(String).valueOf(#filters.bbox ?: 'none') + ':' + T(String).valueOf(#filters.district ?: 'none') + ':' + T(String).valueOf(#filters.metro ?: 'none')")
    fun listMasters(
        filters: MasterCatalogFilters,
        limit: Int? = null,
    ): List<MasterProfileSummaryDto> {
        val projections = searchProjections(filters, limit ?: catalogProperties.searchMaxResults)
        return buildSummaries(projections)
    }

    /**
     * Slot-accurate availability catalog (Fresha-style "free on date X, in the
     * evening"). Two stages:
     *   1. Cheap SQL pre-filter (reuses the date-parameterised `availableToday`
     *      clause with `today = availableDate`) — bounds candidates to the cap.
     *   2. Real free-slot computation over candidates via the batch slot engine,
     *      keeping only masters with ≥1 slot intersecting the selected windows.
     *
     * Behind [MasterAvailabilityFeatureFlag]: when OFF this silently returns the
     * plain catalog list wrapped as a single page (no slot data) so the public
     * endpoint never errors. On Stage-2 timeout/failure it degrades the same way
     * with `degraded = true`.
     *
     * `page`/`size` are 0-based; pagination is in-memory over the capped,
     * slot-verified survivor set.
     */
    @Cacheable(
        "masters-availability",
        key = "T(String).valueOf(#filters.q ?: '') + '|' + #filters.sort.name() + '|' + T(String).valueOf(#filters.city ?: 'all') + '|' + T(String).valueOf(#filters.salonId ?: 'none') + '|' + T(String).valueOf(#filters.category?.name() ?: 'all') + '|' + T(String).valueOf(#filters.priceMinKopecks ?: 'none') + '|' + T(String).valueOf(#filters.priceMaxKopecks ?: 'none') + '|' + T(String).valueOf(#filters.minRating ?: 'none') + '|' + T(String).valueOf(#filters.availableDate) + '|' + #filters.timesOfDay.toString() + '|' + T(String).valueOf(#filters.latitude != null ? T(Math).round(#filters.latitude * 1000) : 'none') + '|' + T(String).valueOf(#filters.longitude != null ? T(Math).round(#filters.longitude * 1000) : 'none') + '|' + T(String).valueOf(#filters.radiusKm ?: 'none') + '|' + T(String).valueOf(#filters.specialization ?: 'none') + '|' + T(String).valueOf(#filters.bbox ?: 'none') + '|' + T(String).valueOf(#filters.district ?: 'none') + '|' + T(String).valueOf(#filters.metro ?: 'none') + '|p' + #page + '|s' + #size",
        // Never cache a degraded (Stage-2 timed-out) result — a transient blip
        // would otherwise pin the unfiltered fallback under this key for the
        // whole 30s TTL.
        unless = "#result.degraded",
    )
    fun listMastersByAvailability(
        filters: MasterCatalogFilters,
        page: Int,
        size: Int,
    ): MasterCatalogPage {
        // Counts cache MISSES only (the @Cacheable short-circuits hits); paired
        // with a request counter at the controller this yields the hit rate.
        meterRegistry.counter("masters.availability.compute").increment()

        val availableDate = filters.availableDate
        if (!availabilityFlag.isEnabled || availableDate == null) {
            // Flag off (or no date): behave like the plain catalog, wrapped.
            val items = listMasters(filters)
            return MasterCatalogPage(items, items.size, 0, items.size, truncated = false, degraded = false)
        }

        val startNanos = System.nanoTime()
        val cap = availabilityFlag.candidateCap

        // ── Stage 1: cheap candidate pre-filter (works that day) ──
        val candidates = searchProjections(
            filters = filters,
            limit = cap,
            availabilityDate = availableDate,
        )
        val truncated = candidates.size >= cap
        if (candidates.isEmpty()) {
            recordLatency(startNanos)
            return MasterCatalogPage(emptyList(), 0, page, size, truncated = false, degraded = false)
        }
        meterRegistry.counter("masters.availability.candidates").increment(candidates.size.toDouble())

        // Services for candidates (category-scoped probe duration).
        val candidateIds = candidates.map { it.getId() }
        val servicesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(candidateIds)
            .let { svcs -> filters.category?.let { c -> svcs.filter { it.category == c } } ?: svcs }
            .groupBy { it.master.id!! }

        // «Цикличный график» (Feature 4) for the candidates — one light query, NOT the big
        // native search query. Threaded into BOTH the next-date batch and the Stage-2 probe so a
        // cyclic master's catalog availability matches their profile (no false "free today").
        // (The coarse `availableToday` DB pre-filter now ALSO reasons over the rotation — its
        // CYCLIC branch is byte-for-byte parity with SlotEngine.CyclicSchedule.isWorkingDay, so a
        // working cyclic master is no longer silently hidden from the "свободно сегодня" filter.
        // The Stage-2 probe still backstops any false positive, so both directions are safe.)
        val cyclicByMaster = masterProfileRepository.findAllById(candidateIds)
            .associate { it.id!! to it.cyclicScheduleOrNull() }

        // ── "Next available date" — derived from ALL candidates (pre-window),
        //    so the escape hatch works even when 0 survive the window filter. ──
        val candidateNextSlots = nextSlotService.findNextSlotBatch(
            masterIds = candidateIds,
            servicesByMaster = servicesByMaster,
            timezones = candidates.associate { it.getId() to it.getTimezone() },
            vacations = candidates.associate { it.getId() to (it.getVacationStart() to it.getVacationEnd()) },
            buffers = candidates.associate { it.getId() to it.getBufferMinutes() },
            slotSteps = candidates.associate { it.getId() to it.getSlotStepMinutes() },
            slotTypes = candidates.associate { it.getId() to SlotType.valueOf(it.getSlotType()) },
            cyclicSchedules = cyclicByMaster,
        )
        val suggestedNextDate = candidateNextSlots.entries
            .mapNotNull { (mid, instant) ->
                if (instant == null) return@mapNotNull null
                val zone = candidates.firstOrNull { it.getId() == mid }?.getTimezone()
                    ?.let { slotEngine.resolveZoneSafe(it) } ?: return@mapNotNull null
                instant.atZone(zone).toLocalDate()
            }
            .minOrNull()
            // The escape hatch must point FORWARD — findNextSlotBatch scans from
            // wall-clock today, so without this a future `availableDate` could
            // surface an earlier date than the one the user already picked.
            ?.takeIf { it.isAfter(availableDate) }

        // ── Stage 2: real slot computation over candidates (timeout-guarded) ──
        val probes = candidates.mapNotNull { proj ->
            val mid = proj.getId()
            val zone = slotEngine.resolveZoneSafe(proj.getTimezone()) ?: return@mapNotNull null
            val shortest = servicesByMaster[mid]?.minByOrNull { it.durationMinutes } ?: return@mapNotNull null
            MasterSlotProbe(
                masterId = mid,
                zone = zone,
                durationSeconds = shortest.durationMinutes * 60L,
                bufferSeconds = proj.getBufferMinutes() * 60L,
                vacationStart = proj.getVacationStart(),
                vacationEnd = proj.getVacationEnd(),
                // «Шаг записи» — the master's real grid, NOT the engine default. A finer probe
                // grid is not merely "more generous": it enumerates candidate starts that do not
                // exist on the master's grid (a booking only blocks the candidates it overlaps),
                // so a 15-min probe can report "free today" for a 60-min-step master who has
                // nothing bookable → false positive on the catalog card.
                slotStepMinutes = proj.getSlotStepMinutes().toLong(),
                // …and the type, for the same reason: on PACKED the master's real grid is
                // "window start + the end of each existing booking", so a FIXED probe would
                // enumerate mid-window starts that the profile page never offers.
                slotType = SlotType.valueOf(proj.getSlotType()),
                cyclicSchedule = cyclicByMaster[mid],
                // TODO feature #13 — catalog availability does not yet honour the daily cap; the
                // MasterSearchProjection would need getMaxBookingsPerDay()+getProfileType() (effective
                // = individual-only). Deferred (forward-looking surface); /slots + write-guard backstop.
            )
        }

        val slotsByMaster = computeDaySlotsWithTimeout(probes, availableDate)
        if (slotsByMaster == null) {
            // Degraded: Stage-2 timed out / failed. Reuse the already-fetched
            // Stage-1 candidates (masters working that day) rather than firing a
            // fresh listMasters query — that would (a) self-invoke past the cache
            // proxy and (b) hammer a DB that just timed us out. No slot data.
            meterRegistry.counter("masters.availability.degraded").increment()
            val pageProjections = candidates.drop(pageOffset(page, size)).take(size)
            val items = buildSummaries(pageProjections, precomputedNextSlots = candidateNextSlots)
            recordLatency(startNanos)
            return MasterCatalogPage(items, candidates.size, page, size, truncated, degraded = true, suggestedNextDate = suggestedNextDate)
        }

        // ── Window intersection (master tz) + survivor capture ──
        data class Survivor(val projection: MasterSearchProjection, val earliest: Instant, val preview: List<Instant>)
        val previewN = availabilityFlag.slotPreviewCount
        val survivors = candidates.mapNotNull { proj ->
            val mid = proj.getId()
            val slots = slotsByMaster[mid] ?: return@mapNotNull null
            if (slots.isEmpty()) return@mapNotNull null
            val zone = slotEngine.resolveZoneSafe(proj.getTimezone()) ?: return@mapNotNull null
            val inWindow = if (filters.timesOfDay.isEmpty()) {
                slots
            } else {
                slots.filter { s ->
                    val lt = s.startsAt.atZone(zone).toLocalTime()
                    filters.timesOfDay.any { it.contains(lt) }
                }
            }
            if (inWindow.isEmpty()) {
                null
            } else {
                Survivor(proj, inWindow.first().startsAt, inWindow.take(previewN).map { it.startsAt })
            }
        }

        // ── Rank ──
        val ranked = if (filters.sort == MasterSort.EARLIEST_AVAILABLE) {
            survivors.sortedWith(
                compareBy<Survivor> { it.earliest }
                    .thenByDescending { it.projection.getAvgRating() }
                    .thenBy { it.projection.getId() },
            )
        } else {
            survivors // preserve deterministic Stage-1 order
        }

        val total = ranked.size
        val pageItems = ranked.drop(pageOffset(page, size)).take(size)

        val earliestByMaster = pageItems.associate { it.projection.getId() to it.earliest }
        val previewByMaster = pageItems.associate { it.projection.getId() to it.preview }
        val dtos = buildSummaries(
            projections = pageItems.map { it.projection },
            precomputedNextSlots = candidateNextSlots,
            earliestByMaster = earliestByMaster,
            previewByMaster = previewByMaster,
        )

        recordLatency(startNanos)
        return MasterCatalogPage(dtos, total, page, size, truncated, degraded = false, suggestedNextDate = suggestedNextDate)
    }

    private fun recordLatency(startNanos: Long) {
        meterRegistry.timer("masters.availability.latency")
            .record(Duration.ofNanos(System.nanoTime() - startNanos))
    }

    private fun computeDaySlotsWithTimeout(
        probes: List<MasterSlotProbe>,
        date: LocalDate,
    ): Map<UUID, List<SlotDto>>? {
        if (probes.isEmpty()) return emptyMap()
        // Bound the public discovery page's latency even if the DB is slow:
        // run Stage-2 on the common pool and abandon it past the budget. Probes
        // carry only primitives/ZoneId, and the batch service opens its own
        // read-only queries, so it is safe off the request thread.
        val future = CompletableFuture.supplyAsync { batchSlotAvailabilityService.computeDaySlots(probes, date) }
        return try {
            future.get(availabilityFlag.stageTwoTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // Stop the completion machinery from re-running callbacks (won't
            // interrupt a blocked JDBC call, but frees the FJ slot sooner).
            future.cancel(true)
            log.warn("availability Stage-2 timed out after {}ms for {} candidates", availabilityFlag.stageTwoTimeoutMs, probes.size)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt() // restore the flag for cooperative shutdown
            log.warn("availability Stage-2 interrupted")
            null
        } catch (e: java.util.concurrent.ExecutionException) {
            log.error("availability Stage-2 failed", e.cause ?: e) // unwrap the real cause
            null
        }
    }

    /** Run the native search, optionally as the availability pre-filter (date-driven). */
    // Overflow-safe in-memory page offset. `page` is only lower-bounded (coerceAtLeast(0)) at
    // the controller, so a huge attacker-supplied `page` makes `page * size` (Int) wrap negative
    // and `List.drop(negative)` throws IllegalArgumentException — an uncaught 500 on a public
    // endpoint. Computing in Long and clamping avoids that; the candidate list is limit-capped, so
    // any offset past its size simply yields an empty page.
    private fun pageOffset(page: Int, size: Int): Int =
        (page.toLong() * size).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    // M5 — no `offset` param on purpose. Deep OFFSET pagination over this native query's
    // dynamic multi-key ORDER BY (match-tier / distance / rating / popularity / newest) is a
    // trap: Postgres would sort-and-discard every preceding row. We never page that way —
    // a single `limit`-bounded candidate set is fetched (offset 0) and paged IN-MEMORY by
    // the callers (candidates.drop(page*size).take(size)), so page depth is naturally capped
    // at the candidate limit. If deep server-side pagination is ever needed, add a per-sort
    // keyset cursor rather than reintroducing OFFSET.
    private fun searchProjections(
        filters: MasterCatalogFilters,
        limit: Int,
        availabilityDate: LocalDate? = null,
    ): List<MasterSearchProjection> {
        val radiusMeters = if (filters.latitude != null) ((filters.radiusKm ?: 10) * 1000) else null
        // Escape ILIKE wildcards (escape char `!`, matches the repository's ESCAPE '!').
        val escapedQuery = filters.q?.let { q ->
            q.replace("!", "!!").replace("%", "!%").replace("_", "!_")
        }
        // Availability mode reuses the date-parameterised "availableToday" clause
        // by passing the requested date as `today` — masters who WORK that day.
        // Exact free-slot + time-window checks happen in Stage 2.
        val useAvailability = availabilityDate != null || filters.availableToday
        val targetDate = availabilityDate ?: filters.today
        val targetDow = targetDate?.dayOfWeek?.name
        // The native ORDER BY has no slot column; EARLIEST_AVAILABLE is re-ranked
        // in memory after Stage 2, so for candidate selection it behaves as DEFAULT.
        // Normalise explicitly (don't rely on the SQL CASE silently falling through).
        val sqlSort = if (filters.sort == MasterSort.EARLIEST_AVAILABLE) MasterSort.DEFAULT.name else filters.sort.name
        // Avito-style tiered ranking: explicit opt-in (?tiered=true — only the
        // home-page popular-service chips set it, /masters?category=X&q=Y&tiered=true)
        // AND both q + category present. Ranks exact service-name matches in
        // the selected city first (tier 1), then same-city category matches
        // (tier 2), then other cities (tier 3) — instead of the strict AND
        // that silently drops masters with uncategorized services. WITHOUT the
        // explicit flag q+category stays strict AND, so search-within-category
        // from the catalog/topbar keeps its semantics. Kept OFF in
        // availability mode: its Stage-1 pre-filter must stay strict.
        val tiered = filters.tiered && filters.q != null && filters.category != null && !useAvailability
        return masterProfileRepository.searchMasters(
            query = escapedQuery,
            city = filters.city,
            salonId = filters.salonId,
            sort = sqlSort,
            category = filters.category?.name,
            priceMinKopecks = filters.priceMinKopecks,
            priceMaxKopecks = filters.priceMaxKopecks,
            minRating = filters.minRating,
            availableToday = useAvailability,
            today = targetDate,
            todayDow = targetDow,
            lat = filters.latitude,
            lng = filters.longitude,
            radiusMeters = radiusMeters,
            bboxMinLat = filters.bbox?.minLat,
            bboxMinLng = filters.bbox?.minLng,
            bboxMaxLat = filters.bbox?.maxLat,
            bboxMaxLng = filters.bbox?.maxLng,
            limit = limit,
            offset = 0,
            requireTax = catalogProperties.requireTaxDeclaration,
            specialization = filters.specialization,
            tiered = tiered,
            metro = filters.metro,
            district = filters.district,
        )
    }

    /**
     * Enrich search projections into summary DTOs: services + variants + intake
     * flags + next-slot + (availability-mode) earliest slot / slot preview.
     * Shared by the plain listing and the availability page so privacy/landmark
     * handling lives in one place.
     */
    private fun buildSummaries(
        projections: List<MasterSearchProjection>,
        precomputedNextSlots: Map<UUID, Instant?>? = null,
        earliestByMaster: Map<UUID, Instant> = emptyMap(),
        previewByMaster: Map<UUID, List<Instant>> = emptyMap(),
    ): List<MasterProfileSummaryDto> {
        val masterIds = projections.map { it.getId() }
        if (masterIds.isEmpty()) return emptyList()

        val serviceEntitiesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
            .groupBy { it.master.id!! }

        // Portfolio card previews — one batch query for the whole page, capped to
        // the first few photos per master (the carousel only shows a handful).
        // REJECTED is excluded by the query (mirrors the public single-profile read).
        val portfolioByMaster: Map<UUID, List<String>> =
            masterPortfolioPhotoRepository.findPublicPreviewsByMasterIdIn(masterIds)
                .groupBy { it.masterId }
                .mapValues { (_, rows) ->
                    rows.take(MasterProfileSummaryDto.CARD_PORTFOLIO_PREVIEW_LIMIT).map { it.displayUrl }
                }

        val allServiceIds = serviceEntitiesByMaster.values.flatMap { svcs -> svcs.map { it.id!! } }
        val variantEntitiesByServiceId = if (allServiceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }

        val intakeFormServiceIds = if (allServiceIds.isNotEmpty()) {
            intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .map { it.service.id!! }.toSet()
        } else {
            emptySet()
        }

        val serviceDtosByMaster = serviceEntitiesByMaster
            .mapValues { (_, services) ->
                services.sortedWith(compareBy({ it.sortOrder }, { it.name }))
                    .map { s ->
                        val variants = variantEntitiesByServiceId[s.id]
                            ?.sortedBy { it.sortOrder }
                            ?.map { ServiceVariantDto.from(it) } ?: emptyList()
                        MasterServiceDto.from(s, variants, hasIntakeForm = s.id in intakeFormServiceIds)
                    }
            }

        // Batch next-slot enrichment (next free slot within ~14d), reused for the
        // per-card "next available" hint. Skip if caller already computed it.
        val nextSlots = precomputedNextSlots ?: nextSlotService.findNextSlotBatch(
            masterIds = masterIds,
            servicesByMaster = serviceEntitiesByMaster,
            timezones = projections.associate { it.getId() to it.getTimezone() },
            vacations = projections.associate { it.getId() to (it.getVacationStart() to it.getVacationEnd()) },
            buffers = projections.associate { it.getId() to it.getBufferMinutes() },
            slotSteps = projections.associate { it.getId() to it.getSlotStepMinutes() },
            slotTypes = projections.associate { it.getId() to SlotType.valueOf(it.getSlotType()) },
        )

        val today = LocalDate.now(clock)
        return projections.map { projection ->
            val id = projection.getId()
            MasterProfileSummaryDto.from(
                projection,
                serviceDtosByMaster[id] ?: emptyList(),
                today,
                nextSlotAt = nextSlots[id],
                distanceKm = MasterProfileSummaryDto.metersToKm(projection.getDistanceMeters()),
                viewerIsOwnerOfRow = false,
                landmarkFromServer = projection.getLandmark(),
                earliestSlotAt = earliestByMaster[id],
                availableSlotsPreview = previewByMaster[id] ?: emptyList(),
                portfolioPreview = portfolioByMaster[id] ?: emptyList(),
            )
        }
    }

    /**
     * Public master profile. Privacy: apply [MasterPrivacyProjection] so
     * GENERALIZED individuals ship a grid-snapped pin + landmark + null address.
     */
    @Cacheable("master-profile", key = "#masterId")
    fun getMasterProfile(masterId: UUID): MasterProfileDto {
        val profile = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        if (!isMasterPubliclyVisible(profile)) throw NotFoundException("Мастер не найден")
        val locationOverride = MasterPrivacyProjection.maskedProjection(
            profile = profile,
            viewerUserId = null,
            landmarkFallback = { lat, lng -> landmarkService.describeByLandmark(lat, lng) },
        )
        return masterProfileService.buildProfileDto(
            profile,
            filterRejected = true,
            locationOverride = locationOverride,
        )
    }

    sealed class SlugLookupResult {
        data class Found(val dto: MasterProfileDto) : SlugLookupResult()
        data class Redirect(val newSlug: String) : SlugLookupResult()
    }

    @Cacheable("master-profile-slug", key = "#slug")
    fun getBySlug(slug: String): SlugLookupResult {
        val profile = masterProfileRepository.findBySlug(slug)
        if (profile != null) {
            if (!isMasterPubliclyVisible(profile)) throw NotFoundException("Мастер не найден")
            val locationOverride = MasterPrivacyProjection.maskedProjection(
                profile = profile,
                viewerUserId = null,
                landmarkFallback = { lat, lng -> landmarkService.describeByLandmark(lat, lng) },
            )
            return SlugLookupResult.Found(
                masterProfileService.buildProfileDto(
                    profile,
                    filterRejected = true,
                    locationOverride = locationOverride,
                ),
            )
        }
        val history = slugHistoryRepository.findBySlugAndActiveTrue(slug)
        if (history != null && history.replacedBy != null) {
            val master = history.master
            if (!isMasterPubliclyVisible(master)) throw NotFoundException("Мастер не найден")
            return SlugLookupResult.Redirect(history.replacedBy)
        }
        throw NotFoundException("Мастер не найден")
    }

    // Single visibility predicate for detail / slots / slug — delegates to the
    // shared [MasterVisibilityPolicy] so list (searchMasters SQL), slots, next-slot,
    // availability, QR, favorites and the sitemap all agree.
    private fun isMasterPubliclyVisible(profile: MasterProfile): Boolean =
        masterVisibilityPolicy.isPubliclyVisible(profile)
}
