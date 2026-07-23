package com.qleex.bookings

import com.qleex.bookings.dto.AnyMasterSlotDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.reviews.repository.ReviewRepository
import org.springframework.cache.annotation.Cacheable
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.UUID

@Service
class AnyMasterSlotService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val reviewRepository: ReviewRepository,
    private val slotEngine: SlotEngine,
    private val batchSlotAvailabilityService: BatchSlotAvailabilityService,
    // Defaulted so existing positional test construction stays valid; Spring
    // injects the configured bean in prod.
    private val catalogProperties: com.qleex.masters.MasterCatalogProperties = com.qleex.masters.MasterCatalogProperties(),
) {
    companion object {
        const val MAX_CANDIDATES = 50
        const val MAX_RESULTS = 50
        const val MAX_MASTER_LOAD = 500
    }

    @Cacheable(value = ["any-master-slots"], key = "#category.name() + ':' + #date + ':' + (#city ?: 'ALL')")
    fun findSlots(category: ServiceCategory, date: LocalDate, city: String?): List<AnyMasterSlotDto> {
        // 1. Find candidate masters — active, optionally filtered by city
        val activeMasters = if (city != null) {
            masterProfileRepository.findAllByIsActiveTrueAndCityIgnoreCase(city)
        } else {
            masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(0, MAX_MASTER_LOAD)).content
        }
        // V23 moderation gate: same predicate as the catalog — a non-APPROVED
        // (PENDING/REJECTED/BLOCKED) master is hidden, so don't surface their
        // slots via the 'any master' path either.
        val approvedMasters = activeMasters.filter {
            it.moderationStatus == com.qleex.masters.enums.MasterModerationStatus.APPROVED
        }
        // Tax-visibility gate (ЗоЗПП ст.10): same predicate as the catalog — an
        // undeclared-tax master is hidden, so don't surface their slots via the
        // 'any master' path either.
        val masters = if (catalogProperties.requireTaxDeclaration) {
            approvedMasters.filter { it.taxStatus != com.qleex.masters.enums.TaxStatus.NOT_SET }
        } else {
            approvedMasters
        }

        if (masters.isEmpty()) return emptyList()

        // 2. Load all active services for these masters, filter by category
        val masterIds = masters.map { it.id!! }
        val servicesByMaster = masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(masterIds)
            .filter { it.category == category }
            .groupBy { it.master.id!! }

        // Filter masters that actually have matching services
        val candidateMasters = masters.filter { servicesByMaster.containsKey(it.id!!) }
        if (candidateMasters.isEmpty()) return emptyList()

        // 3. Get ratings for deterministic ordering (batch query to avoid N+1)
        val candidateIds0 = candidateMasters.map { it.id!! }
        val ratingsByMaster: Map<UUID, Double?> = if (candidateIds0.isNotEmpty()) {
            reviewRepository.averageRatingsByMasterIdIn(candidateIds0)
                .associate { it.getMasterId() to it.getAvgRating() }
        } else {
            emptyMap()
        }

        // 4. Deterministic candidate ordering: rating DESC, then id
        val sortedCandidates = candidateMasters
            .sortedWith(compareByDescending<MasterProfile> { ratingsByMaster[it.id] ?: 0.0 }.thenBy { it.id })
            .take(MAX_CANDIDATES)

        // 5. Load variants for all candidate services
        val allServiceIds = servicesByMaster.values.flatten().map { it.id!! }
        val variantsByService = if (allServiceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }

        // 6. Resolve per-master probe (duration/buffer/zone) + carry the display
        //    service/variant/price for mapping the slots back to AnyMasterSlotDto.
        data class Resolved(
            val master: MasterProfile,
            val service: com.qleex.masters.entity.MasterService,
            val firstVariant: com.qleex.masters.entity.ServiceVariant?,
            val priceKopecks: Long,
            val rating: Double?,
        )
        val resolvedByMaster = LinkedHashMap<UUID, Resolved>()
        val probes = mutableListOf<MasterSlotProbe>()

        for (master in sortedCandidates) {
            val mid = master.id!!
            val zone = slotEngine.resolveZoneSafe(master.timezone) ?: continue
            val services = servicesByMaster[mid] ?: continue

            // Use the first matching service (cheapest by base price)
            val service = services.minByOrNull { it.priceKopecks } ?: continue
            val variants = variantsByService[service.id] ?: emptyList()

            // Duration: max variant duration or base
            val durationMinutes = if (variants.isNotEmpty()) {
                variants.maxOf { it.durationMinutes }
            } else {
                service.durationMinutes
            }

            // Price: min variant price or base (in kopecks)
            val priceKopecks = if (variants.isNotEmpty()) {
                variants.minOf { it.priceKopecks }
            } else {
                service.priceKopecks
            }

            resolvedByMaster[mid] = Resolved(
                master = master,
                service = service,
                firstVariant = variants.minByOrNull { it.priceKopecks },
                priceKopecks = priceKopecks,
                rating = ratingsByMaster[mid],
            )
            probes.add(
                MasterSlotProbe(
                    masterId = mid,
                    zone = zone,
                    durationSeconds = durationMinutes * 60L,
                    bufferSeconds = master.bufferMinutes * 60L,
                    vacationStart = master.vacationStart,
                    vacationEnd = master.vacationEnd,
                    maxBookingsPerDay = master.effectiveDailyBookingCap, // feature #13
                    slotStepMinutes = master.slotStepMinutes.toLong(), // «шаг записи»
                    slotType = master.slotType, // «тип слотов»
                    // «Цикличный график» (Feature 4) — MUST be set here too: this is the
                    // "any available master" public surface and the last probe path. Omitting it
                    // made cyclic masters weekly-only here (invisible if pure-cyclic, or offered
                    // rotation-off-day slots that the write guard then rejects).
                    cyclicSchedule = master.cyclicScheduleOrNull(),
                )
            )
        }

        // 7. Batch-compute real slots, then map to DTOs
        val slotsByMaster = batchSlotAvailabilityService.computeDaySlots(probes, date)
        val allSlots = mutableListOf<AnyMasterSlotDto>()

        for ((mid, r) in resolvedByMaster) {
            val daySlots = slotsByMaster[mid] ?: continue
            for (slot in daySlots) {
                allSlots.add(
                    AnyMasterSlotDto(
                        startsAt = slot.startsAt,
                        endsAt = slot.endsAt,
                        masterId = mid,
                        masterName = r.master.displayName,
                        masterSlug = r.master.slug,
                        masterAvatarUrl = r.master.avatarUrl,
                        masterRating = r.rating,
                        serviceId = r.service.id!!,
                        serviceTitle = r.service.name,
                        // M4 — Long arithmetic.
                        price = r.priceKopecks / 100,
                        variantId = r.firstVariant?.id,
                        variantName = r.firstVariant?.name,
                    )
                )
            }
        }

        // 8. Deterministic ranking: startsAt ASC, rating DESC, price ASC, masterId
        return allSlots
            .sortedWith(
                compareBy<AnyMasterSlotDto> { it.startsAt }
                    .thenByDescending { it.masterRating ?: 0.0 }
                    .thenBy { it.price }
                    .thenBy { it.masterId }
            )
            .take(MAX_RESULTS)
    }
}
