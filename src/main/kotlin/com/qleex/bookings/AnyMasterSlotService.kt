package com.qleex.bookings

import com.qleex.bookings.dto.AnyMasterSlotDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.TimeWindow
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.reviews.repository.ReviewRepository
import org.springframework.cache.annotation.Cacheable
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class AnyMasterSlotService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val bookingRepository: BookingRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
    private val reviewRepository: ReviewRepository,
    private val slotEngine: SlotEngine,
    private val clock: Clock,
) {
    companion object {
        const val MAX_CANDIDATES = 50
        const val MAX_RESULTS = 50
        const val MAX_MASTER_LOAD = 500
    }

    @Cacheable(value = ["any-master-slots"], key = "#category.name() + ':' + #date + ':' + (#city ?: 'ALL')")
    fun findSlots(category: ServiceCategory, date: LocalDate, city: String?): List<AnyMasterSlotDto> {
        // 1. Find candidate masters — active, optionally filtered by city
        val masters = if (city != null) {
            masterProfileRepository.findAllByIsActiveTrueAndCityIgnoreCase(city)
        } else {
            masterProfileRepository.findAllByIsActiveTrue(PageRequest.of(0, MAX_MASTER_LOAD)).content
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

        val candidateIds = sortedCandidates.map { it.id!! }

        // 5. Batch-load schedules, exceptions, bookings, time blocks
        val allSchedules = masterScheduleRepository.findAllByMasterIdIn(candidateIds)
            .groupBy { it.master.id!! }

        val allExceptions = masterScheduleExceptionRepository
            .findAllByMasterIdInAndExceptionDateBetween(candidateIds, date, date)
            .groupBy { it.master.id!! }

        // Booking range: the whole day plus some buffer for durations
        val maxDuration = servicesByMaster.values.flatten().maxOfOrNull { it.durationMinutes } ?: 60
        val maxBuffer = sortedCandidates.maxOfOrNull { it.bufferMinutes } ?: 0
        val now = Instant.now(clock)

        // Compute a safe range for all candidates (UTC-based safety margin)
        val rangeStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().minus(1, ChronoUnit.DAYS)
        val rangeEnd = date.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant()
            .plus(maxDuration.toLong(), ChronoUnit.MINUTES)
            .plusSeconds(maxBuffer * 60L)

        val allBookings = bookingRepository.findNonCancelledForMastersInRange(candidateIds, rangeStart, rangeEnd)
            .groupBy { it.master.id!! }

        val allTimeBlocks = timeBlockRepository.findOverlappingRange(candidateIds, rangeStart, rangeEnd)
            .groupBy { it.master.id!! }

        // 6. Load variants for all candidate services
        val allServiceIds = servicesByMaster.values.flatten().map { it.id!! }
        val variantsByService = if (allServiceIds.isNotEmpty()) {
            serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(allServiceIds)
                .groupBy { it.service.id!! }
        } else {
            emptyMap()
        }

        // 7. Compute slots per master
        val allSlots = mutableListOf<AnyMasterSlotDto>()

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
            val durationSeconds = durationMinutes * 60L
            val bufferSeconds = master.bufferMinutes * 60L

            // Price: min variant price or base (in kopecks)
            val priceKopecks = if (variants.isNotEmpty()) {
                variants.minOf { it.priceKopecks }
            } else {
                service.priceKopecks
            }

            // Build SlotSearchContext
            val schedules = allSchedules[mid] ?: emptyList()
            val exceptions = allExceptions[mid] ?: emptyList()
            val bookings = allBookings[mid] ?: emptyList()
            val blocks = allTimeBlocks[mid] ?: emptyList()

            val ctx = SlotEngine.SlotSearchContext(
                zone = zone,
                now = now,
                durationSeconds = durationSeconds,
                bufferSeconds = bufferSeconds,
                vacationStart = master.vacationStart,
                vacationEnd = master.vacationEnd,
                schedulesByDow = schedules.groupBy { it.dayOfWeek }
                    .mapValues { (_, v) -> v.map { TimeWindow(it.startTime, it.endTime) } },
                exceptionsByDate = exceptions.associateBy { it.exceptionDate },
                bookings = bookings.map { SlotEngine.BookingSlice(it.startsAt, it.endsAt) },
                timeBlocks = blocks.map { SlotEngine.TimeBlockSlice(it.startsAt, it.endsAt) },
            )

            val daySlots = slotEngine.findSlotsForDay(ctx, date)
            val rating = ratingsByMaster[mid]
            val firstVariant = variants.minByOrNull { it.priceKopecks }

            for (slot in daySlots) {
                allSlots.add(
                    AnyMasterSlotDto(
                        startsAt = slot.startsAt,
                        endsAt = slot.endsAt,
                        masterId = mid,
                        masterName = master.displayName,
                        masterSlug = master.slug,
                        masterAvatarUrl = master.avatarUrl,
                        masterRating = rating,
                        serviceId = service.id!!,
                        serviceTitle = service.name,
                        // M4 — Long arithmetic.
                        price = priceKopecks / 100,
                        variantId = firstVariant?.id,
                        variantName = firstVariant?.name,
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
