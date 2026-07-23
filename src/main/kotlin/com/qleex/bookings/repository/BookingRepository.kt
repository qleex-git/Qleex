package com.qleex.bookings.repository

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.Optional
import java.util.UUID

interface BookingRepository : JpaRepository<Booking, UUID>, BookingClientListRepository {

    @Query("SELECT nextval('booking_number_seq')", nativeQuery = true)
    fun nextBookingNumber(): Long

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): Optional<Booking>

    /**
     * PR-18 review-fix MED-1 — `findByIdForUpdate` variant that fetch-joins
     * the four LAZY associations the [BookingService.assignSalonMaster] flow
     * needs to populate the BookingReassignedEventData snapshot fields. Avoids
     * 4× extra SELECTs (client, master, service, salonMaster) inside the
     * pessimistic-write lock window. Locking discipline is identical to
     * [findByIdForUpdate]; only the fetch profile differs.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT b FROM Booking b
        JOIN FETCH b.client
        JOIN FETCH b.master m
        JOIN FETCH m.user
        JOIN FETCH b.service
        LEFT JOIN FETCH b.salonMaster
        LEFT JOIN FETCH b.salonResource
        WHERE b.id = :id
        """,
    )
    fun findByIdForUpdateWithEnrichment(@Param("id") id: UUID): Optional<Booking>

    // N+1 fix — the booking-list read paths (BookingQueryService.getMyBookings /
    // getMyBookingsPaged) feed every row into BookingReadEnrichmentService.assembleDto,
    // which reads non-id fields off booking.master (cancellationWindowHours, avgRating,
    // reviewCount, minAdvanceMinutes, isActive, timezone), booking.service.isActive,
    // booking.master.user + booking.client (chat policy) and booking.salonMaster —
    // each a distinct lazy proxy that would otherwise trigger one SELECT per row (up to
    // LEGACY_LIMIT=500 per call). All graphed associations are ToOne, so this stays a
    // single query with LEFT JOINs and is safe with Page pagination. serviceItems is
    // intentionally NOT graphed: enrichBookingList batch-loads it separately and passes
    // it in, so fetching that ToMany here would only risk in-memory Page pagination.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "salonMaster", "salonResource"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("""
        SELECT b FROM Booking b
        WHERE (:status IS NULL OR b.status = :status)
          AND (:clientId IS NULL OR b.client.id = :clientId)
          AND (:masterId IS NULL OR b.master.id = :masterId)
          AND (CAST(:fromTime AS java.time.Instant) IS NULL OR b.startsAt >= :fromTime)
          AND (CAST(:toTime AS java.time.Instant) IS NULL OR b.startsAt < :toTime)
        ORDER BY b.startsAt DESC
    """)
    fun findAllFiltered(
        @Param("status") status: BookingStatus?,
        @Param("clientId") clientId: UUID?,
        @Param("masterId") masterId: UUID?,
        @Param("fromTime") fromTime: Instant?,
        @Param("toTime") toTime: Instant?,
        pageable: Pageable,
    ): Page<Booking>

    /**
     * Same as [findAllFiltered] but pinned to a single [BookingSource]. Used by the
     * moderation gate: a BLOCKED master's paged booking list must show ONLY
     * `WALK_IN` (offline) bookings and hide every online source. Filtering in the
     * query (not post-filtering the mapped page) keeps `totalElements` / page counts
     * correct so pagination doesn't return short/empty pages.
     */
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "salonMaster", "salonResource"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("""
        SELECT b FROM Booking b
        WHERE (:status IS NULL OR b.status = :status)
          AND (:clientId IS NULL OR b.client.id = :clientId)
          AND (:masterId IS NULL OR b.master.id = :masterId)
          AND b.source = :source
        ORDER BY b.startsAt DESC
    """)
    fun findAllFilteredBySource(
        @Param("status") status: BookingStatus?,
        @Param("clientId") clientId: UUID?,
        @Param("masterId") masterId: UUID?,
        @Param("source") source: BookingSource,
        pageable: Pageable,
    ): Page<Booking>

    fun findAllByClientIdOrderByStartsAtDesc(clientId: UUID): List<Booking>

    // See findAllFiltered — same @EntityGraph rationale (legacy getMyBookings path,
    // capped at LEGACY_LIMIT=500 rows, each enriched via assembleDto).
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "salonMaster", "salonResource"], type = EntityGraph.EntityGraphType.LOAD)
    fun findAllByClientIdOrderByStartsAtDescIdDesc(clientId: UUID, pageable: Pageable): Page<Booking>

    fun findAllByMasterIdOrderByStartsAtDesc(masterId: UUID): List<Booking>

    // See findAllFiltered — same @EntityGraph rationale (legacy getMyBookings path).
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "salonMaster", "salonResource"], type = EntityGraph.EntityGraphType.LOAD)
    fun findAllByMasterIdOrderByStartsAtDescIdDesc(masterId: UUID, pageable: Pageable): Page<Booking>

    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id = :masterId
          AND b.startsAt < :dayEnd
          AND b.endsAt > :dayStart
          AND b.status <> :cancelledStatus
        ORDER BY b.startsAt
    """)
    fun findNonCancelledForMasterOnDay(
        @Param("masterId") masterId: UUID,
        @Param("dayStart") dayStart: Instant,
        @Param("dayEnd") dayEnd: Instant,
        @Param("cancelledStatus") cancelledStatus: BookingStatus,
    ): List<Booking>

    /**
     * OCCUPANCY scope — [findNonCancelledForMasterOnDay] narrowed to the master's OWN
     * chair (`salon_master_id IS NULL`).
     *
     * ## Why the pair exists
     *
     * `master_id` on a booking answers two different questions at once: *which business
     * owns this booking* and *whose physical calendar does it occupy*. For an INDIVIDUAL
     * master the two coincide. For a `SALON_OWNER` they do not: every salon booking
     * carries `master_id = owner` **and** `salon_master_id = <employee>`, so the employee's
     * booking sits on the OWNER's `master_id` while occupying a completely different
     * person's time.
     *
     * Business aggregations (revenue, CRM, client lists, reviews, admin cascades) want the
     * unscoped query — "salon as a business" is the right reading there. Availability —
     * which slots are free, may this booking be written — must use THIS one, or the owner's
     * personal slots disappear the moment any employee is busy, and two employees of the
     * same owner can never hold overlapping bookings.
     *
     * Mirrors the `no_master_double_booking` EXCLUDE constraint, which since V86 carries
     * the same `salon_master_id IS NULL` predicate. Employee-vs-employee overlap is guarded
     * separately by `no_salon_master_double_booking`.
     */
    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id = :masterId
          AND b.salonMaster IS NULL
          AND b.startsAt < :dayEnd
          AND b.endsAt > :dayStart
          AND b.status <> :cancelledStatus
        ORDER BY b.startsAt
    """)
    fun findPersonalNonCancelledForMasterOnDay(
        @Param("masterId") masterId: UUID,
        @Param("dayStart") dayStart: Instant,
        @Param("dayEnd") dayEnd: Instant,
        @Param("cancelledStatus") cancelledStatus: BookingStatus,
    ): List<Booking>

    /**
     * feature #13 — count of a master's non-cancelled bookings overlapping a day (same
     * overlap predicate as [findNonCancelledForMasterOnDay], so "hide slots" and "reject
     * booking" stay consistent). `excludeBookingId` skips a booking being moved/rescheduled.
     *
     * Deliberately NOT personal-scoped: `effectiveDailyBookingCap` is null for every
     * `SALON_OWNER` profile (see `MasterProfile.effectiveDailyBookingCap`), so this query
     * only ever runs for INDIVIDUAL masters — for whom `salon_master_id` is always NULL
     * and the two scopes are the same set.
     */
    @Query("""
        SELECT COUNT(b) FROM Booking b
        WHERE b.master.id = :masterId
          AND b.startsAt < :dayEnd
          AND b.endsAt > :dayStart
          AND b.status <> :cancelledStatus
          AND (:excludeBookingId IS NULL OR b.id <> :excludeBookingId)
    """)
    fun countNonCancelledForMasterOnDay(
        @Param("masterId") masterId: UUID,
        @Param("dayStart") dayStart: Instant,
        @Param("dayEnd") dayEnd: Instant,
        @Param("cancelledStatus") cancelledStatus: BookingStatus,
        @Param("excludeBookingId") excludeBookingId: UUID?,
    ): Long

    // B5 — eager-load the ToOne associations that ReminderScheduler.enrichWithCrm reads
    // via booking.toNotificationData(). The scheduler runs outside any @Transactional
    // (ScheduledJobExecutor) with open-in-view=false, so without this the entities are
    // detached and every 24h reminder fails with LazyInitializationException (silently
    // swallowed as "Missing CRM data, skipping"). Mirrors findByStatusAndEndsAtBefore.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("""
        SELECT b FROM Booking b
        WHERE b.status IN :statuses
          AND b.reminder24hSentAt IS NULL
          AND b.startsAt > :windowStart
          AND b.startsAt <= :windowEnd
        ORDER BY b.startsAt ASC
    """)
    fun findNeedingReminder24h(
        @Param("windowStart") windowStart: Instant,
        @Param("windowEnd") windowEnd: Instant,
        @Param("statuses") statuses: List<BookingStatus>,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    /**
     * V23 — a master's future non-terminal bookings (PENDING/CONFIRMED, starting
     * now-or-later). Used when an admin blocks a master to cancel each one so
     * clients get the standard cancellation notification. Returns just the ids
     * so the caller can re-load each under its own pessimistic lock + transaction
     * (the per-booking cancel path locks the row itself).
     */
    @Query(
        """
        SELECT b.id FROM Booking b
        WHERE b.master.id = :masterId
          AND b.status IN :statuses
          AND b.startsAt >= :now
        ORDER BY b.startsAt ASC
        """,
    )
    fun findFutureNonTerminalBookingIdsByMaster(
        @Param("masterId") masterId: UUID,
        @Param("now") now: Instant,
        @Param("statuses") statuses: List<BookingStatus>,
    ): List<UUID>

    /**
     * Client-side twin of [findFutureNonTerminalBookingIdsByMaster]: a CLIENT's future
     * non-terminal bookings (PENDING/CONFIRMED, starting now-or-later). Used when an admin
     * bans/suspends a client to cancel each one (masters get the standard cancellation
     * notification). Returns just the ids so each cancel runs under its own lock + tx.
     */
    @Query(
        """
        SELECT b.id FROM Booking b
        WHERE b.client.id = :clientId
          AND b.status IN :statuses
          AND b.startsAt >= :now
        ORDER BY b.startsAt ASC
        """,
    )
    fun findFutureNonTerminalBookingIdsByClient(
        @Param("clientId") clientId: UUID,
        @Param("now") now: Instant,
        @Param("statuses") statuses: List<BookingStatus>,
    ): List<UUID>

    // findNeedingReminder1h removed 2026-05-22 — 1h reminder cadence dropped.
    // See ReminderScheduler + V61__drop_reminder_1h.sql.

    /**
     * Backlog-safe selection for the post-visit review-request (C1). NO hard lower
     * time bound on "how recently completed" beyond the review window itself: if the
     * scheduler is down for hours, completed bookings still get picked up after
     * recovery (they only drop out once review_request_sent_at is set, or the 30-day
     * review window closes — beyond that ReviewPolicy refuses the review anyway).
     *
     * Filters: COMPLETED, not yet handled, completed in [windowStart, windowEnd]
     * (windowStart = now - REVIEW_WINDOW_DAYS, windowEnd = now - 2h grace so we don't
     * ping mid-visit), client has a Telegram chat, and no review exists yet.
     * EntityGraph eager-loads exactly what toNotificationData() reads.
     */
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("""
        SELECT b FROM Booking b
        WHERE b.status = com.qleex.bookings.enums.BookingStatus.COMPLETED
          AND b.reviewRequestSentAt IS NULL
          AND b.completedAt > :windowStart
          AND b.completedAt <= :windowEnd
          AND b.client.telegramClientChatId IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM Review r WHERE r.booking = b)
        ORDER BY b.completedAt ASC
    """)
    fun findNeedingReviewRequest(
        @Param("windowStart") windowStart: Instant,
        @Param("windowEnd") windowEnd: Instant,
        pageable: Pageable,
    ): List<Booking>

    // Uses b.cancelledAt (set once at cancellation time, never mutated) instead of b.updatedAt —
    // the latter is bumped by unrelated edits (master notes, reminder timestamps, aftercare flags)
    // and would cause an old late-cancel to re-enter a "past N days" scoring window.
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.cancelledBy = 'CLIENT' AND b.isLateCancellation = true AND b.cancelledAt > :since")
    fun countLateCancellationsByClientSince(@Param("clientId") clientId: UUID, @Param("since") since: Instant): Long

    // B5 — @EntityGraph eager-loads the four ToOne associations that
    // toNotificationData() reads (service, master, master.user, client).
    // The ToMany serviceItems uses @Fetch(SUBSELECT) on the entity, so a
    // single subselect fetches all items for the page in one query.
    // Combined: 2 queries per scheduler tick instead of 1+4N.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT b FROM Booking b WHERE b.status = :status AND b.endsAt < :cutoff ORDER BY b.endsAt ASC")
    fun findByStatusAndEndsAtBefore(
        @Param("status") status: BookingStatus,
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    fun countByStatus(status: BookingStatus): Long

    // T2.4 — claimable-stub preview: non-cancelled bookings across a set of stub clients (a registering
    // phone can match several stubs). Guard with a non-empty id set (an empty IN () is invalid SQL).
    fun countByClientIdInAndStatusNot(clientIds: Collection<UUID>, status: BookingStatus): Long

    fun existsByClientIdAndStatusIn(clientId: UUID, statuses: Collection<BookingStatus>): Boolean
    fun existsByMasterIdAndStatusIn(masterId: UUID, statuses: Collection<BookingStatus>): Boolean

    // Targeted existence check for lifecycle guards (e.g. salon deletion). Replaces
    // a prior findAllByMasterIdOrderByStartsAtDesc load-and-filter-in-memory path
    // that pulled every booking for the master into the JPA session.
    fun existsByMasterIdAndStatusInAndStartsAtAfter(
        masterId: UUID,
        statuses: Collection<BookingStatus>,
        startsAt: Instant,
    ): Boolean
    fun existsByMasterIdAndClientId(masterId: UUID, clientId: UUID): Boolean

    // Like above but excludes a status (used for the package-issue gate — a CANCELLED-only "relationship"
    // must not be enough to grant a real redeemable abonement; require ≥1 non-cancelled booking).
    fun existsByMasterIdAndClientIdAndStatusNot(masterId: UUID, clientId: UUID, status: BookingStatus): Boolean

    // Walk-in dup-lookup (A2): most-recent booking with this master (any status) for "last visit",
    // and the most-recent COMPLETED one to pre-select the last service.
    fun findFirstByMasterIdAndClientIdOrderByStartsAtDesc(masterId: UUID, clientId: UUID): Booking?
    fun findFirstByMasterIdAndClientIdAndStatusOrderByStartsAtDesc(masterId: UUID, clientId: UUID, status: BookingStatus): Booking?

    fun countByMasterId(masterId: UUID): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status = :status")
    fun countByMasterIdAndStatus(@Param("masterId") masterId: UUID, @Param("status") status: BookingStatus): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status = 'CANCELLED' AND b.cancelledBy = :cancelledBy")
    fun countByMasterIdAndCancelledBy(@Param("masterId") masterId: UUID, @Param("cancelledBy") cancelledBy: CancelledBy): Long

    // НПД-base (Налоговая копилка #6): net professional income from COMPLETED bookings whose
    // appointment falls in [start, end). Net = service price snapshot minus discount (what the client
    // actually owed). Gift-card redemptions are NOT subtracted — that's a payment method, still income.
    // startsAt anchors the income to the month the service was rendered.
    @Query(
        """
        SELECT COALESCE(SUM(b.servicePriceSnapshotKopecks - b.discountAmountKopecks), 0L)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
          AND b.startsAt >= :start AND b.startsAt < :end
        """,
    )
    fun sumCompletedNetRevenueByMasterBetween(
        @Param("masterId") masterId: UUID,
        @Param("start") start: Instant,
        @Param("end") end: Instant,
    ): Long

    // Demand heatmap (#10): the start instants of this master's non-cancelled bookings since :since.
    // Day-of-week × hour is bucketed in Kotlin in the master's timezone (avoids native AT TIME ZONE).
    @Query("SELECT b.startsAt FROM Booking b WHERE b.master.id = :masterId AND b.status <> 'CANCELLED' AND b.startsAt >= :since")
    fun findStartsAtByMasterSince(@Param("masterId") masterId: UUID, @Param("since") since: Instant): List<Instant>

    // --- Master growth signals (Продвижение hub) ---

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.source = :source")
    fun countByMasterIdAndSource(@Param("masterId") masterId: UUID, @Param("source") source: BookingSource): Long

    // Non-CANCELLED only — "+N за неделю" must reflect real new business, and feeds the top_of_week
    // ranking below; counting cancellations would inflate the delta and make the badge booking-spam
    // gameable. Consistent with bookings30dCount (COMPLETED-only) used by frequently_booked.
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.createdAt >= :since AND b.status <> 'CANCELLED'")
    fun countByMasterIdCreatedSince(@Param("masterId") masterId: UUID, @Param("since") since: Instant): Long

    // Top-of-week rank: how many masters created strictly MORE non-cancelled bookings than :threshold
    // since :since. Native (JPQL has no FROM-subquery). Own rank = result + 1, so top_of_week iff
    // result < MAX_RANK. NOTE: ties share the tier — N masters with the same count all qualify, so
    // "top 3" is a tier, not a hard cap of 3 holders (acceptable; keeps the query a single COUNT).
    @Query(
        value = """
            SELECT COUNT(*) FROM (
                SELECT master_id FROM bookings
                WHERE created_at >= :since
                  AND status <> 'CANCELLED'
                GROUP BY master_id
                HAVING COUNT(*) > :threshold
            ) busier
        """,
        nativeQuery = true,
    )
    fun countMastersBusierSince(@Param("since") since: Instant, @Param("threshold") threshold: Long): Long

    // --- Client reputation (batch) ---

    // Uses b.noShowAt (set once at NO_SHOW transition, never mutated) instead of
    // b.updatedAt — same correctness reason as countLateCancellationsByClientSince.
    @Query("SELECT b.client.id AS clientId, COUNT(b) AS count FROM Booking b WHERE b.client.id IN :clientIds AND b.status = 'NO_SHOW' AND b.noShowAt > :since GROUP BY b.client.id")
    fun countRecentNoShowsByClientIds(@Param("clientIds") clientIds: List<UUID>, @Param("since") since: Instant): List<ClientCountProjection>

    @Query("SELECT b.client.id AS clientId, COUNT(b) AS count FROM Booking b WHERE b.client.id IN :clientIds AND b.status = 'NO_SHOW' GROUP BY b.client.id")
    fun countNoShowsByClientIds(@Param("clientIds") clientIds: List<UUID>): List<ClientCountProjection>

    // See countLateCancellationsByClientSince — batch variant must use the same b.cancelledAt filter
    // so master-dashboard enrichment agrees with the single-client scoring path.
    @Query("SELECT b.client.id AS clientId, COUNT(b) AS count FROM Booking b WHERE b.client.id IN :clientIds AND b.cancelledBy = 'CLIENT' AND b.isLateCancellation = true AND b.cancelledAt > :since GROUP BY b.client.id")
    fun countLateCancellationsByClientIdsSince(@Param("clientIds") clientIds: List<UUID>, @Param("since") since: Instant): List<ClientCountProjection>

    @Query("SELECT b.client.id AS clientId, COUNT(b) AS count FROM Booking b WHERE b.client.id IN :clientIds AND b.master.id = :masterId AND b.status = 'COMPLETED' GROUP BY b.client.id")
    fun countCompletedByClientIdsAndMaster(@Param("clientIds") clientIds: List<UUID>, @Param("masterId") masterId: UUID): List<ClientCountProjection>

    // --- Client reputation (single) ---

    // See countRecentNoShowsByClientIds — same b.noShowAt filter for single-client path.
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.status = 'NO_SHOW' AND b.noShowAt > :since")
    fun countNoShowsByClientSince(@Param("clientId") clientId: UUID, @Param("since") since: Instant): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.status = :status")
    fun countByClientIdAndStatus(@Param("clientId") clientId: UUID, @Param("status") status: BookingStatus): Long

    /** «Есть ли у клиента хоть одна живая запись» — реферальная атрибуция требует причинности. */
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.status <> :status")
    fun countByClientIdAndStatusNot(@Param("clientId") clientId: UUID, @Param("status") status: BookingStatus): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.master.id = :masterId AND b.status = :status")
    fun countByClientIdAndMasterIdAndStatus(@Param("clientId") clientId: UUID, @Param("masterId") masterId: UUID, @Param("status") status: BookingStatus): Long

    // --- CRM: paginated client list ---

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
    """)
    fun findDistinctClientsByMaster(
        @Param("masterId") masterId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :masterId AND cta.tag.id = :tagId
          )
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :masterId AND cta.tag.id = :tagId
          )
    """)
    fun findDistinctClientsByMasterAndTag(
        @Param("masterId") masterId: UUID,
        @Param("tagId") tagId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
          AND LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status = 'COMPLETED'
          AND LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
    """)
    fun findDistinctClientsByMasterAndName(
        @Param("masterId") masterId: UUID,
        @Param("q") q: String,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    // --- CRM: ACTIVE client list (T0.2) ---
    // Mirrors findDistinctClientsByMaster* but includes clients with ANY non-CANCELLED
    // booking, so a freshly-logged walk-in / off-platform client appears in the CRM
    // immediately — before the visit is marked COMPLETED. visits / spend / lastVisit stay
    // COMPLETED-only (money + visit metrics must reflect real completed visits); the row
    // merely EXISTS for any non-cancelled booking. Ordered by most-recent-or-upcoming
    // activity (MAX over non-cancelled) so just-added clients surface at the top. The
    // COMPLETED-only variants above are kept verbatim for the CSV export path.
    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               SUM(CASE WHEN b.status = 'COMPLETED' THEN 1 ELSE 0 END) AS totalVisits,
               COALESCE(SUM(CASE WHEN b.status = 'COMPLETED' THEN b.servicePriceSnapshotKopecks ELSE 0 END), 0) AS totalSpendKopecks,
               MAX(CASE WHEN b.status = 'COMPLETED' THEN b.startsAt END) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
    """)
    fun findActiveClientsByMaster(
        @Param("masterId") masterId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               SUM(CASE WHEN b.status = 'COMPLETED' THEN 1 ELSE 0 END) AS totalVisits,
               COALESCE(SUM(CASE WHEN b.status = 'COMPLETED' THEN b.servicePriceSnapshotKopecks ELSE 0 END), 0) AS totalSpendKopecks,
               MAX(CASE WHEN b.status = 'COMPLETED' THEN b.startsAt END) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :masterId AND cta.tag.id = :tagId
          )
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :masterId AND cta.tag.id = :tagId
          )
    """)
    fun findActiveClientsByMasterAndTag(
        @Param("masterId") masterId: UUID,
        @Param("tagId") tagId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    // Matches name OR phone: :q is the raw query (name LIKE), :qDigits is the digits-only
    // form (phone LIKE against the PHONE identity) — null when the query has no digits, so a
    // pure-name search never matches every phone. Phone search lets a master find a nameless
    // stub / Telegram client by number (T0.2). Scoped to this master's own clients.
    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               SUM(CASE WHEN b.status = 'COMPLETED' THEN 1 ELSE 0 END) AS totalVisits,
               COALESCE(SUM(CASE WHEN b.status = 'COMPLETED' THEN b.servicePriceSnapshotKopecks ELSE 0 END), 0) AS totalSpendKopecks,
               MAX(CASE WHEN b.status = 'COMPLETED' THEN b.startsAt END) AS lastVisitAt
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
          AND (
            LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
            OR (:qDigits IS NOT NULL AND EXISTS (
                SELECT 1 FROM com.qleex.users.entity.UserAuthIdentity i
                WHERE i.user.id = b.client.id AND i.provider = 'PHONE'
                  AND i.providerUserId LIKE CONCAT('%', :qDigits, '%')
            ))
            OR (:qDigits IS NOT NULL AND b.client.stubPhoneE164 LIKE CONCAT('%', :qDigits, '%'))
          )
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.master.id = :masterId AND b.status <> 'CANCELLED'
          AND (
            LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
            OR (:qDigits IS NOT NULL AND EXISTS (
                SELECT 1 FROM com.qleex.users.entity.UserAuthIdentity i
                WHERE i.user.id = b.client.id AND i.provider = 'PHONE'
                  AND i.providerUserId LIKE CONCAT('%', :qDigits, '%')
            ))
            OR (:qDigits IS NOT NULL AND b.client.stubPhoneE164 LIKE CONCAT('%', :qDigits, '%'))
          )
    """)
    fun findActiveClientsByMasterAndName(
        @Param("masterId") masterId: UUID,
        @Param("q") q: String,
        @Param("qDigits") qDigits: String?,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    // --- CRM: batch visit dates + last note ---

    @Query("SELECT b.client.id AS clientId, b.startsAt AS startsAt FROM Booking b WHERE b.client.id IN :clientIds AND b.master.id = :masterId AND b.status = 'COMPLETED' ORDER BY b.startsAt")
    fun findCompletedVisitDatesByClientIdsAndMaster(@Param("clientIds") clientIds: List<UUID>, @Param("masterId") masterId: UUID): List<com.qleex.clientnotes.dto.VisitDateProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.masterNote AS masterNote
        FROM Booking b
        WHERE b.client.id IN :clientIds AND b.master.id = :masterId
          AND b.status = 'COMPLETED' AND b.masterNote IS NOT NULL
          AND b.startsAt = (
              SELECT MAX(b2.startsAt) FROM Booking b2
              WHERE b2.client.id = b.client.id AND b2.master.id = :masterId
                AND b2.status = 'COMPLETED' AND b2.masterNote IS NOT NULL
          )
    """)
    fun findLastMasterNoteByClientIdsAndMaster(@Param("clientIds") clientIds: List<UUID>, @Param("masterId") masterId: UUID): List<com.qleex.clientnotes.dto.LastVisitNoteProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.service.id AS serviceId
        FROM Booking b
        WHERE b.client.id IN :clientIds AND b.master.id = :masterId AND b.status = 'COMPLETED'
          AND b.startsAt = (
              SELECT MAX(b2.startsAt) FROM Booking b2
              WHERE b2.client.id = b.client.id AND b2.master.id = :masterId AND b2.status = 'COMPLETED'
          )
    """)
    fun findLastServiceIdByClientIdsAndMaster(@Param("clientIds") clientIds: List<UUID>, @Param("masterId") masterId: UUID): List<com.qleex.clientnotes.dto.LastServiceProjection>

    // --- Salon CRM: salon-scoped client discovery ---

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
    """)
    fun findDistinctClientsBySalonMasters(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.salonMaster.id = :salonMasterId AND b.status = 'COMPLETED'
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.salonMaster.id = :salonMasterId AND b.status = 'COMPLETED'
    """)
    fun findDistinctClientsBySingleSalonMaster(
        @Param("salonMasterId") salonMasterId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :ownerMasterId AND cta.tag.id = :tagId
          )
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
          AND b.client.id IN (
              SELECT cta.client.id FROM com.qleex.clientnotes.entity.ClientTagAssignment cta
              WHERE cta.master.id = :ownerMasterId AND cta.tag.id = :tagId
          )
    """)
    fun findDistinctClientsBySalonMastersAndTag(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        @Param("ownerMasterId") ownerMasterId: UUID,
        @Param("tagId") tagId: UUID,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.client.name AS clientName, b.client.avatarUrl AS clientAvatarUrl,
               COUNT(b) AS totalVisits,
               COALESCE(SUM(b.servicePriceSnapshotKopecks), 0) AS totalSpendKopecks,
               MAX(b.startsAt) AS lastVisitAt
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
          AND LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
        GROUP BY b.client.id, b.client.name, b.client.avatarUrl
        ORDER BY MAX(b.startsAt) DESC
    """,
        countQuery = """
        SELECT COUNT(DISTINCT b.client.id)
        FROM Booking b
        WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED'
          AND LOWER(b.client.name) LIKE LOWER(CONCAT('%', :q, '%'))
    """)
    fun findDistinctClientsBySalonMastersAndName(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        @Param("q") q: String,
        pageable: Pageable,
    ): Page<com.qleex.clientnotes.dto.MasterClientProjection>

    @Query("SELECT b.client.id AS clientId, b.startsAt AS startsAt FROM Booking b WHERE b.client.id IN :clientIds AND b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED' ORDER BY b.startsAt")
    fun findCompletedVisitDatesByClientIdsAndSalonMasters(
        @Param("clientIds") clientIds: List<UUID>,
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
    ): List<com.qleex.clientnotes.dto.VisitDateProjection>

    @Query("""
        SELECT b.client.id AS clientId, b.masterNote AS masterNote
        FROM Booking b
        WHERE b.client.id IN :clientIds AND b.salonMaster.id IN :salonMasterIds
          AND b.status = 'COMPLETED' AND b.masterNote IS NOT NULL
          AND b.startsAt = (
              SELECT MAX(b2.startsAt) FROM Booking b2
              WHERE b2.client.id = b.client.id AND b2.salonMaster.id IN :salonMasterIds
                AND b2.status = 'COMPLETED' AND b2.masterNote IS NOT NULL
          )
    """)
    fun findLastMasterNoteByClientIdsAndSalonMasters(
        @Param("clientIds") clientIds: List<UUID>,
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
    ): List<com.qleex.clientnotes.dto.LastVisitNoteProjection>

    // --- Salon CRM: visit history for a client across all salon masters ---

    // M14 — Pageable. CRM "visit history" lookup over a salon's master pool.
    // An active client across years can have hundreds of completed visits;
    // caller (SalonClientService) renders the most recent set, doesn't need
    // the full history materialised in heap.
    @Query("SELECT b FROM Booking b WHERE b.client.id = :clientId AND b.salonMaster.id IN :salonMasterIds AND b.status = 'COMPLETED' ORDER BY b.startsAt DESC")
    fun findCompletedByClientAndSalonMasters(
        @Param("clientId") clientId: UUID,
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        pageable: Pageable,
    ): List<Booking>

    // --- Favorites enriched ---

    // M14 — Pageable. Favorites enrichment (last visit, total spent) doesn't
    // need every historical booking — only the most recent N per master to
    // render the favorites card. Caller passes a small pageable.
    @Query("SELECT b FROM Booking b WHERE b.client.id = :clientId AND b.master.id IN :masterIds AND b.status = 'COMPLETED' ORDER BY b.startsAt DESC")
    fun findCompletedByClientAndMasters(
        @Param("clientId") clientId: UUID,
        @Param("masterIds") masterIds: List<UUID>,
        pageable: Pageable,
    ): List<Booking>

    // --- Lifecycle scheduler ---

    // B5 — see findByStatusAndEndsAtBefore comment for the @EntityGraph rationale.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT b FROM Booking b WHERE b.status = 'CONFIRMED' AND b.startsAt < :cutoff AND b.arrivedReminderSentAt IS NULL ORDER BY b.startsAt ASC")
    fun findConfirmedNeedingArrivalReminder(
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    // B5 — see findByStatusAndEndsAtBefore comment for the @EntityGraph rationale.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT b FROM Booking b WHERE b.status = 'CLIENT_ARRIVED' AND b.endsAt < :cutoff AND b.completeReminderSentAt IS NULL ORDER BY b.endsAt ASC")
    fun findArrivedNeedingCompleteReminder(
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    // B5 — see findByStatusAndEndsAtBefore comment for the @EntityGraph rationale.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT b FROM Booking b WHERE b.status = 'CLIENT_ARRIVED' AND b.endsAt < :cutoff AND b.autoCompletedAt IS NULL ORDER BY b.endsAt ASC")
    fun findArrivedForAutoComplete(
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    // B5 — see findByStatusAndEndsAtBefore comment for the @EntityGraph rationale.
    @EntityGraph(attributePaths = ["service", "master", "master.user", "client", "serviceItems"], type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT b FROM Booking b WHERE b.status = 'CONFIRMED' AND b.endsAt < :cutoff AND b.autoCompletedAt IS NULL ORDER BY b.endsAt ASC")
    fun findConfirmedForAutoComplete(
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status IN ('PENDING', 'CONFIRMED') AND b.startsAt >= :rangeStart AND b.startsAt < :rangeEnd")
    fun countActiveBookingsForMasterInRange(@Param("masterId") masterId: UUID, @Param("rangeStart") rangeStart: Instant, @Param("rangeEnd") rangeEnd: Instant): Long

    // True interval-overlap (startsAt < rangeEnd AND endsAt > rangeStart), not
    // start-containment — catches a booking that starts before the window but runs
    // into it. Used for availability probes that must mirror the GIST anti-overlap.
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status IN ('PENDING', 'CONFIRMED') AND b.startsAt < :rangeEnd AND b.endsAt > :rangeStart")
    fun countActiveBookingsForMasterOverlapping(@Param("masterId") masterId: UUID, @Param("rangeStart") rangeStart: Instant, @Param("rangeEnd") rangeEnd: Instant): Long

    // OCCUPANCY scope — see [findPersonalNonCancelledForMasterOnDay] for why the pair exists.
    // Availability probes must ask about the master's OWN chair; an employee's booking on the
    // owner's master_id occupies a different person's time.
    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.salonMaster IS NULL AND b.status IN ('PENDING', 'CONFIRMED') AND b.startsAt < :rangeEnd AND b.endsAt > :rangeStart")
    fun countPersonalActiveBookingsForMasterOverlapping(@Param("masterId") masterId: UUID, @Param("rangeStart") rangeStart: Instant, @Param("rangeEnd") rangeEnd: Instant): Long

    // --- Retention: rebook candidates ---
    //
    // M18 — the OFFSET variant of findRebookCandidates was removed here
    // (was lines ~452-490 pre-audit). It had zero callers in src/, only the
    // keyset variant below is in use (RebookCandidateService.kt:27). Dead
    // OFFSET pagination on the `bookings` partial index is an outright trap:
    // a future caller using OFFSET=50000 would force a full sort of the
    // COMPLETED partial index just to skip rows it doesn't want — the keyset
    // version (idx_bookings_rebook_keyset, V47) is the only correct choice
    // at scale.

    @Query(
        value = """
            SELECT DISTINCT ON (b.client_id, b.master_id)
                b.client_id AS clientId, u.name AS clientName,
                u.telegram_client_chat_id AS clientChatId,
                b.master_id AS masterId, mp.id AS masterProfileId,
                mp.display_name AS masterDisplayName,
                mp.slug AS masterSlug, mp.timezone AS masterTimezone,
                b.service_id AS lastServiceId,
                ms.name AS lastServiceName,
                ms.is_active AS lastServiceActive,
                b.starts_at AS lastVisitAt
            FROM bookings b
            JOIN users u ON u.id = b.client_id
            JOIN master_profiles mp ON mp.id = b.master_id
            JOIN master_services ms ON ms.id = b.service_id
            WHERE b.status = 'COMPLETED'
              AND u.status = 'ACTIVE'
              AND mp.is_active = true
              AND b.starts_at < :overdueCutoff
              AND NOT EXISTS (SELECT 1 FROM bookings fb
                  WHERE fb.client_id = b.client_id AND fb.master_id = b.master_id
                  AND fb.status IN ('PENDING', 'CONFIRMED'))
              AND NOT EXISTS (SELECT 1 FROM notification_category_opt_outs nco
                  WHERE nco.user_id = b.client_id AND nco.category = 'REBOOK_REMINDERS')
              AND NOT EXISTS (SELECT 1 FROM retention_reminders rr
                  WHERE rr.client_id = b.client_id AND rr.master_id = b.master_id
                  AND rr.created_at > :cooldownCutoff)
              AND (:lastClientId IS NULL OR (b.client_id, b.master_id) > (CAST(:lastClientId AS UUID), CAST(:lastMasterId AS UUID)))
            ORDER BY b.client_id, b.master_id, b.starts_at DESC
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findRebookCandidatesKeyset(
        @Param("overdueCutoff") overdueCutoff: Instant,
        @Param("cooldownCutoff") cooldownCutoff: Instant,
        @Param("limit") limit: Int,
        @Param("lastClientId") lastClientId: UUID?,
        @Param("lastMasterId") lastMasterId: UUID?,
    ): List<com.qleex.retention.dto.RebookCandidateProjection>

    @Query("""
        SELECT b FROM Booking b
        WHERE b.completedAt IS NOT NULL
          AND b.aftercareSentAt IS NULL
          AND b.completedAt BETWEEN :windowStart AND :windowEnd
        ORDER BY b.completedAt ASC
    """)
    fun findNeedingAftercare(
        @Param("windowStart") windowStart: Instant,
        @Param("windowEnd") windowEnd: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<Booking>

    @Query("""
        SELECT b FROM Booking b WHERE b.service.id = :serviceId
          AND b.status IN :statuses AND b.startsAt > :now ORDER BY b.startsAt
    """)
    fun findFutureByServiceId(
        @Param("serviceId") serviceId: UUID,
        @Param("statuses") statuses: List<BookingStatus>,
        @Param("now") now: Instant,
    ): List<Booking>

    // M14 — Pageable. MasterScheduleCommandService uses this on schedule
    // edits to find affected bookings in the changed window. For dense
    // schedules + long windows (90-day reschedule), this can be a few
    // hundred rows; pageable bounds the heap impact.
    @Query("""
        SELECT b FROM Booking b WHERE b.master.id = :masterId
          AND b.status IN :statuses AND b.startsAt >= :rangeStart AND b.startsAt < :rangeEnd
          ORDER BY b.startsAt
    """)
    fun findFutureInRange(
        @Param("masterId") masterId: UUID,
        @Param("statuses") statuses: List<BookingStatus>,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
        pageable: Pageable,
    ): List<Booking>

    /**
     * OCCUPANCY scope of [findFutureInRange] — see [findPersonalNonCancelledForMasterOnDay].
     *
     * Used by the schedule-edit / vacation auto-cancel paths: changing the OWNER's own weekly
     * hours or sending the OWNER on vacation must only touch bookings on the owner's own
     * chair. A salon employee keeps working (and keeps her bookings) when the owner takes a
     * week off — she has her own `SalonMasterSchedule` and her own vacation fields.
     */
    @Query("""
        SELECT b FROM Booking b WHERE b.master.id = :masterId AND b.salonMaster IS NULL
          AND b.status IN :statuses AND b.startsAt >= :rangeStart AND b.startsAt < :rangeEnd
          ORDER BY b.startsAt
    """)
    fun findPersonalFutureInRange(
        @Param("masterId") masterId: UUID,
        @Param("statuses") statuses: List<BookingStatus>,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
        pageable: Pageable,
    ): List<Booking>

    fun existsByRecurringBookingIdAndStartsAt(recurringBookingId: UUID, startsAt: Instant): Boolean

    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id IN :masterIds
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND b.status <> 'CANCELLED'
    """)
    fun findNonCancelledForMastersInRange(
        @Param("masterIds") masterIds: Collection<UUID>,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<Booking>

    // OCCUPANCY scope of [findNonCancelledForMastersInRange] — see
    // [findPersonalNonCancelledForMasterOnDay] for why the pair exists. Every batched
    // slot/next-slot/reschedule/time-block path uses this one.
    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id IN :masterIds
          AND b.salonMaster IS NULL
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND b.status <> 'CANCELLED'
    """)
    fun findPersonalNonCancelledForMastersInRange(
        @Param("masterIds") masterIds: Collection<UUID>,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<Booking>

    // --- Calendar: intersect range [from, to) for master ---

    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id = :masterId
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND (:status IS NULL OR b.status = :status)
        ORDER BY b.startsAt
    """)
    fun findIntersectingRange(
        @Param("masterId") masterId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
        @Param("status") status: BookingStatus?,
    ): List<Booking>

    // --- Calendar: intersect range [from, to) for salon (fetch-join salonMaster to avoid N+1) ---

    @Query("""
        SELECT b FROM Booking b
        LEFT JOIN FETCH b.salonMaster
        LEFT JOIN FETCH b.salonResource
        WHERE b.master.id = :masterId
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND (:status IS NULL OR b.status = :status)
        ORDER BY b.startsAt
    """)
    fun findSalonIntersectingRange(
        @Param("masterId") masterId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
        @Param("status") status: BookingStatus?,
    ): List<Booking>

    // --- Slot overlap check by salon master ---

    @Query("""
        SELECT b FROM Booking b
        WHERE b.salonMaster.id = :salonMasterId
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND b.status <> 'CANCELLED'
        ORDER BY b.startsAt
    """)
    fun findBySalonMasterInRange(
        @Param("salonMasterId") salonMasterId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
    ): List<Booking>

    // --- Salon health ---

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.salonMaster.id IN :salonMasterIds AND b.createdAt > :after")
    fun countBySalonMasterIdInAndCreatedAtAfter(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        @Param("after") after: Instant,
    ): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.salonMaster.id IN :salonMasterIds AND b.status = :status AND b.createdAt > :after")
    fun countBySalonMasterIdInAndStatusAndCreatedAtAfter(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        @Param("status") status: String,
        @Param("after") after: Instant,
    ): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.salonMaster.id IN :salonMasterIds AND b.status = 'CANCELLED' AND b.cancelledBy = :cancelledBy AND b.createdAt > :after")
    fun countCancelledBySalonMasterIdsAndCancelledByAfter(
        @Param("salonMasterIds") salonMasterIds: List<UUID>,
        @Param("cancelledBy") cancelledBy: com.qleex.bookings.enums.CancelledBy,
        @Param("after") after: Instant,
    ): Long

    // --- Calendar: intersect range [from, to) for client ---

    @Query("""
        SELECT b FROM Booking b
        WHERE b.client.id = :clientId
          AND b.startsAt < :rangeEnd
          AND b.endsAt > :rangeStart
          AND (:status IS NULL OR b.status = :status)
        ORDER BY b.startsAt
    """)
    fun findClientIntersectingRange(
        @Param("clientId") clientId: UUID,
        @Param("rangeStart") rangeStart: Instant,
        @Param("rangeEnd") rangeEnd: Instant,
        @Param("status") status: BookingStatus?,
    ): List<Booking>
}
