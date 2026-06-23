package com.qleex.waitlist

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.lock.SchedulerLockService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import com.qleex.waitlist.dto.AddToWaitlistDto
import com.qleex.waitlist.dto.MasterWaitlistEntryDto
import com.qleex.waitlist.dto.WaitlistEntryDto
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class WaitlistService(
    private val repository: WaitlistEntryRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val matchingService: WaitlistMatchingService,
    private val offerService: WaitlistOfferService,
    private val rankingService: WaitlistRankingService,
    private val lockService: SchedulerLockService,
    private val properties: WaitlistProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun addToWaitlist(user: User, dto: AddToWaitlistDto): WaitlistEntryDto {
        if (!properties.enabled) throw BusinessRuleException("Очередь ожидания временно отключена")

        val today = LocalDate.now(clock)
        if (dto.desiredDate.isBefore(today)) {
            throw BusinessRuleException("Нельзя записаться в очередь на прошедшую дату")
        }

        val master = masterProfileRepository.findById(dto.masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        if (!master.isActive) throw BusinessRuleException("Мастер неактивен")

        val service = masterServiceRepository.findById(dto.serviceId)
            .orElseThrow { NotFoundException("Услуга не найдена") }
        if (!service.isActive) throw BusinessRuleException("Услуга неактивна")
        if (service.master.id != master.id) throw BusinessRuleException("Услуга не принадлежит этому мастеру")

        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        val masterId = requireNotNull(master.id) { "persisted master lacks id" }
        val serviceId = requireNotNull(service.id) { "persisted service lacks id" }

        // C1 — only an ACTIVE/OFFERED entry blocks a new join; a CANCELLED/EXPIRED/BOOKED entry for
        // the same tuple must NOT block re-entry (mirrors the partial unique index, V44).
        if (repository.existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
                userId, masterId, serviceId, dto.desiredDate,
                listOf(WaitlistEntryStatus.ACTIVE, WaitlistEntryStatus.OFFERED))) {
            throw BusinessRuleException("Вы уже в очереди ожидания на эту услугу и дату")
        }

        val activeStatuses = listOf(WaitlistEntryStatus.ACTIVE, WaitlistEntryStatus.OFFERED)
        val clientCount = repository.countByClientIdAndStatusIn(userId, activeStatuses)
        if (clientCount >= properties.maxEntriesPerClient) {
            throw BusinessRuleException("Максимум ${properties.maxEntriesPerClient} записей в очереди ожидания")
        }

        val masterServiceDateCount = repository.countByMasterIdAndServiceIdAndDesiredDateAndStatusIn(
            masterId, serviceId, dto.desiredDate, activeStatuses)
        if (masterServiceDateCount >= properties.maxEntriesPerMasterServiceDate) {
            throw BusinessRuleException("Очередь заполнена для этой услуги и даты")
        }

        val zone = try { ZoneId.of(master.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val expiresAt = dto.desiredDate.plusDays(1).atStartOfDay(zone).toInstant()

        val entry = try {
            repository.save(
                WaitlistEntry(
                    client = user,
                    master = master,
                    service = service,
                    desiredDate = dto.desiredDate,
                    desiredTimeFrom = dto.desiredTimeFrom,
                    desiredTimeTo = dto.desiredTimeTo,
                    expiresAt = expiresAt,
                ),
            )
        } catch (ex: DataIntegrityViolationException) {
            // Lost the TOCTOU race to a concurrent join for the same tuple — the partial unique
            // (uq_waitlist_client_master_service_date_active) rejected the second insert. Surface the
            // friendly 409 rather than a 500.
            throw BusinessRuleException("Вы уже в очереди ожидания на эту услугу и дату")
        }

        meterRegistry.counter("waitlist.added").increment()
        log.info("User {} joined waitlist for master {} service {} on {}", user.id, master.id, service.id, dto.desiredDate)

        return WaitlistEntryDto.from(entry)
    }

    @Transactional
    fun removeFromWaitlist(user: User, entryId: UUID) {
        val entry = repository.findById(entryId)
            .orElseThrow { NotFoundException("Запись в очереди не найдена") }

        if (entry.client.id != user.id) throw AccessDeniedException("Это не ваша запись в очереди")

        if (entry.status != WaitlistEntryStatus.ACTIVE && entry.status != WaitlistEntryStatus.OFFERED) {
            throw BusinessRuleException("Невозможно отменить запись в очереди со статусом ${entry.status}")
        }

        entry.status = WaitlistEntryStatus.CANCELLED
        entry.cancelledAt = Instant.now(clock)
        repository.save(entry)

        meterRegistry.counter("waitlist.removed").increment()
    }

    @Transactional(readOnly = true)
    fun getMyWaitlist(user: User): List<WaitlistEntryDto> {
        val activeStatuses = listOf(WaitlistEntryStatus.ACTIVE, WaitlistEntryStatus.OFFERED)
        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        return repository.findAllByClientIdAndStatusInOrderByDesiredDateAsc(userId, activeStatuses)
            .map { WaitlistEntryDto.from(it) }
    }

    /**
     * T2.1 — the master's own queue for one day (ACTIVE + OFFERED, FIFO position). The caller
     * ([MasterWaitlistController]) has already resolved + authorised the master's own profile, so this
     * takes the profile id directly (no new MasterProfile dependency here). Read-only; the fetch-join
     * keeps client/service eager so the mapping can't trip a LazyInitializationException.
     */
    @Transactional(readOnly = true)
    fun getMasterQueueForDate(masterProfileId: UUID, date: LocalDate): List<MasterWaitlistEntryDto> {
        val activeStatuses = listOf(WaitlistEntryStatus.ACTIVE, WaitlistEntryStatus.OFFERED)
        return repository.findMasterQueueForDate(masterProfileId, date, activeStatuses)
            .mapIndexed { index, entry -> MasterWaitlistEntryDto.from(entry, index + 1) }
    }

    @Transactional
    fun markBookedIfMatching(clientId: UUID, masterId: UUID, serviceId: UUID, date: LocalDate, bookingId: UUID) {
        val activeStatuses = listOf(WaitlistEntryStatus.ACTIVE, WaitlistEntryStatus.OFFERED)
        val entry = repository.findByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
            clientId, masterId, serviceId, date, activeStatuses,
        ) ?: return

        val bookedAt = Instant.now(clock)
        val offeredAt = entry.offeredAt
        entry.status = WaitlistEntryStatus.BOOKED
        entry.bookedAt = bookedAt
        entry.convertedBookingId = bookingId
        repository.save(entry)

        meterRegistry.counter("waitlist.booked").increment()
        // #12 Инкр.4 — offer→booking latency (auto-fill conversion speed). Only offer-driven
        // conversions carry offeredAt; an ACTIVE entry converting via a normal booking does not.
        offeredAt?.let { meterRegistry.timer("waitlist.fill_latency").record(Duration.between(it, bookedAt)) }
        log.info("Waitlist entry {} converted to booking {}", entry.id, bookingId)
    }

    fun evaluateWaitlistForDate(masterProfileId: UUID, date: LocalDate, reason: String) {
        if (!properties.enabled) return
        if (date.isBefore(LocalDate.now(clock))) return

        lockService.withLock("waitlist:$masterProfileId:$date", Duration.ofMinutes(2)) {
            meterRegistry.counter("waitlist.evaluated", "reason", reason).increment()

            if (repository.existsByMasterIdAndDesiredDateAndStatus(masterProfileId, date, WaitlistEntryStatus.OFFERED)) {
                log.debug("Skipping waitlist evaluation for {}:{} — offer already pending", masterProfileId, date)
                return@withLock
            }

            val eligible = matchingService.findMatchingEntries(masterProfileId, date)
            if (eligible.isEmpty()) {
                meterRegistry.counter("waitlist.no_match").increment()
                return@withLock
            }

            // #12 Инкр.1 — предлагаем слот самому лояльному из тех, у кого он реально доступен
            // (раньше было строго FIFO `eligible.first()`); FIFO остаётся tiebreaker внутри ранкера.
            offerService.issueOffer(rankingService.rank(masterProfileId, eligible).first())
        }
    }
}
