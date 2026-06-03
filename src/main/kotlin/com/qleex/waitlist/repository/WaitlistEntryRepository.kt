package com.qleex.waitlist.repository

import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

interface WaitlistEntryRepository : JpaRepository<WaitlistEntry, UUID> {

    fun existsByClientIdAndMasterIdAndServiceIdAndDesiredDate(
        clientId: UUID, masterId: UUID, serviceId: UUID, desiredDate: LocalDate,
    ): Boolean

    fun countByClientIdAndStatusIn(clientId: UUID, statuses: Collection<WaitlistEntryStatus>): Int

    fun countByMasterIdAndServiceIdAndDesiredDateAndStatusIn(
        masterId: UUID, serviceId: UUID, desiredDate: LocalDate, statuses: Collection<WaitlistEntryStatus>,
    ): Int

    fun findAllByClientIdAndStatusInOrderByDesiredDateAsc(
        clientId: UUID, statuses: Collection<WaitlistEntryStatus>,
    ): List<WaitlistEntry>

    fun findAllByMasterIdAndDesiredDateAndStatusOrderByCreatedAtAsc(
        masterId: UUID, desiredDate: LocalDate, status: WaitlistEntryStatus,
    ): List<WaitlistEntry>

    fun existsByMasterIdAndDesiredDateAndStatus(
        masterId: UUID, desiredDate: LocalDate, status: WaitlistEntryStatus,
    ): Boolean

    fun findByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
        clientId: UUID, masterId: UUID, serviceId: UUID, desiredDate: LocalDate,
        statuses: Collection<WaitlistEntryStatus>,
    ): WaitlistEntry?

    // @Transactional on the repository method (proxied bean) is required: the
    // only caller is WaitlistScheduler, whose own @Transactional wrappers are
    // defeated by self-invocation (same-bean call bypasses the AOP proxy), so
    // without it the @Modifying UPDATE runs with no active transaction and
    // throws TransactionRequiredException — the waitlist-lifecycle job failed
    // every run. The repository proxy applies this reliably regardless of caller.
    @Transactional
    @Modifying
    @Query("UPDATE WaitlistEntry e SET e.status = 'EXPIRED' WHERE e.status = 'ACTIVE' AND e.expiresAt < :now")
    fun expireActiveEntries(now: Instant): Int

    @Transactional
    @Modifying
    @Query("UPDATE WaitlistEntry e SET e.status = 'EXPIRED' WHERE e.status = 'OFFERED' AND e.offerExpiresAt < :now")
    fun expireOfferedEntries(now: Instant): Int

    @Query("""
        SELECT DISTINCT e.master.id, e.desiredDate FROM WaitlistEntry e
        WHERE e.status = 'OFFERED' AND e.offerExpiresAt < :now
    """)
    fun findExpiredOfferMasterDates(now: Instant): List<Array<Any>>
}
