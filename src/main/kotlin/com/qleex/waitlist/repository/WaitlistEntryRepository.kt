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

    /**
     * Fetch-join client/master/service so the claim flow (intentionally non-@Transactional, so a
     * gist rollback doesn't poison the retry loop) can read their fields after the Hibernate session
     * closes without a LazyInitializationException (the associations are FetchType.LAZY).
     */
    @Query(
        "SELECT e FROM WaitlistEntry e JOIN FETCH e.client JOIN FETCH e.master JOIN FETCH e.service WHERE e.id = :id",
    )
    fun findByIdWithDetails(id: UUID): WaitlistEntry?

    // #12 Инкр.1/C1 — re-entry after a terminal entry: only ACTIVE/OFFERED block a new join (mirrors
    // the partial unique index). Without the status filter a CANCELLED/EXPIRED entry blocked re-joining.
    fun existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
        clientId: UUID, masterId: UUID, serviceId: UUID, desiredDate: LocalDate,
        statuses: Collection<WaitlistEntryStatus>,
    ): Boolean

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

    /**
     * The offer path (WaitlistMatchingService.findMatchingEntries → ranking →
     * WaitlistOfferService.issueOffer). Fetch-join client/master/service so issueOffer reads their
     * fields (master.isActive / service.isActive / client.telegramClientChatId, master.displayName/…)
     * in ONE query rather than per-association lazy loads in the non-@Transactional offer chain.
     *
     * NB: this is an N+1 optimisation + defence-in-depth, NOT a confirmed crash fix. A real-PG
     * integration test (WaitlistManualOfferIntegrationTest) showed the derived (non-fetch-join) finder
     * does NOT throw LazyInitializationException on this path with OSIV off — the detached-entity
     * LazyInit originally expected here did not occur in this Hibernate setup. Mirrors
     * findByIdWithDetails / findMasterQueueForDate for consistency.
     */
    @Query(
        "SELECT e FROM WaitlistEntry e JOIN FETCH e.client JOIN FETCH e.master JOIN FETCH e.service " +
            "WHERE e.master.id = :masterId AND e.desiredDate = :desiredDate AND e.status = :status " +
            "ORDER BY e.createdAt ASC",
    )
    fun findAllByMasterIdAndDesiredDateAndStatusOrderByCreatedAtAsc(
        masterId: UUID, desiredDate: LocalDate, status: WaitlistEntryStatus,
    ): List<WaitlistEntry>

    /**
     * T2.1 — the master-facing queue view for one day (ACTIVE + OFFERED, FIFO by createdAt = the
     * position the client sees). Fetch-joins client + service so the master DTO can read their names
     * after the session closes without N+1 / LazyInitializationException (bounded by the
     * max-entries-per-master-service-date cap, but the fetch-join keeps it one query regardless).
     */
    @Query(
        "SELECT e FROM WaitlistEntry e JOIN FETCH e.client JOIN FETCH e.service " +
            "WHERE e.master.id = :masterId AND e.desiredDate = :desiredDate AND e.status IN :statuses " +
            "ORDER BY e.createdAt ASC",
    )
    fun findMasterQueueForDate(
        masterId: UUID, desiredDate: LocalDate, statuses: Collection<WaitlistEntryStatus>,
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
