package com.qleex.bookings

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Master-facing **realized income** — offline-safe, per-booking settlement blend.
 *
 * `income(booking) = captured DEPOSIT payment if one exists, else (snapshot − discount)`.
 *
 * This mirrors the per-booking rule documented in
 * `com.qleex.analytics.query.BookingRevenueQueries`: a completed booking that has a captured
 * payment is counted from the payment; every other completed booking is counted from its price
 * snapshot net of discount. So the number is correct whether `app.payments.enabled` is on or off,
 * and a period spanning the payments cutover is never double- nor under-counted — there is no
 * global flag switch. `payments` is `UNIQUE(booking_id, role)`, so the `LEFT JOIN` on a captured
 * `DEPOSIT` row can never fan out.
 *
 * `discount_amount_kopecks` is 0 for offline bookings today (promo codes apply only when payments
 * are on — see `BookingService`), so net == gross in the current RU default; subtracting it keeps
 * the definition correct once payments ship. Tips (`role='TIP'`) are NOT income. Attributed by
 * `completed_at` + `bookings.master_id` (a solo master, or a salon owner = whole-salon aggregate;
 * per-staff salon attribution lives in the payroll module). All money in kopecks (`Long`).
 */
@Component
@Transactional(readOnly = true)
class MasterIncomeQueries(
    @PersistenceContext private val em: EntityManager,
) {
    /** One realized-income value for the master over `[from, to)` (by `completed_at`). */
    fun incomeKopecks(masterId: UUID, from: Instant, to: Instant): Long =
        (
            em.createNativeQuery("SELECT COALESCE(SUM($INCOME), 0) $FROM_COMPLETED")
                .bind(masterId, from, to)
                .singleResult as Number
        ).toLong()

    /**
     * Retail product-sale revenue for the master over `[from, to)` (by `sold_at`). Kept SEPARATE from
     * booking income so it can be shown as its own line without distorting service GMV/margin (retail
     * has no per-service COGS). The `retail_sales` table always exists (empty until retail is sold).
     */
    fun retailIncomeKopecks(masterId: UUID, from: Instant, to: Instant): Long =
        (
            em.createNativeQuery(
                "SELECT COALESCE(SUM(total_kopecks), 0) FROM retail_sales " +
                    "WHERE master_id = :masterId AND sold_at >= :from AND sold_at < :to",
            ).bind(masterId, from, to).singleResult as Number
        ).toLong()

    /** Completed-booking count for the master over `[from, to)` (by `completed_at`). */
    fun completedCount(masterId: UUID, from: Instant, to: Instant): Long =
        (
            em.createNativeQuery(
                "SELECT COUNT(*) FROM bookings b WHERE b.master_id = :masterId " +
                    "AND b.status = 'COMPLETED' AND b.completed_at >= :from AND b.completed_at < :to",
            ).bind(masterId, from, to).singleResult as Number
        ).toLong()

    /**
     * Realized **service** income for ONE salon staff member over `[from, to)` — keyed on
     * `bookings.salon_master_id` (the actual performer), not `master_id` (the salon owner). Same
     * settlement blend as [incomeKopecks]. This is the per-staff dimension the payroll module needs;
     * owner-performed salon bookings have `salon_master_id IS NULL` and are excluded here by design.
     */
    fun incomeBySalonMaster(salonMasterId: UUID, from: Instant, to: Instant): Long =
        (
            em.createNativeQuery("SELECT COALESCE(SUM($INCOME), 0) $FROM_COMPLETED_STAFF")
                .bindStaff(salonMasterId, from, to)
                .singleResult as Number
        ).toLong()

    /** Completed-booking count for ONE salon staff member over `[from, to)` (by `salon_master_id`). */
    fun completedCountBySalonMaster(salonMasterId: UUID, from: Instant, to: Instant): Long =
        (
            em.createNativeQuery(
                "SELECT COUNT(*) FROM bookings b WHERE b.salon_master_id = :salonMasterId " +
                    "AND b.status = 'COMPLETED' AND b.completed_at >= :from AND b.completed_at < :to",
            ).bindStaff(salonMasterId, from, to).singleResult as Number
        ).toLong()

    /**
     * Daily realized income + completed count, bucketed by `completed_at` day in [zoneId] (sparse).
     * Analytics passes `"UTC"` (aligns with the booking/payment timelines); the earnings chart passes
     * the master's own timezone so days match the master's calendar. [zoneId] is bound as a parameter.
     */
    @Suppress("UNCHECKED_CAST")
    fun incomeByDay(masterId: UUID, from: Instant, to: Instant, zoneId: String = "UTC"): List<DayIncome> =
        (
            em.createNativeQuery(
                // GROUP BY/ORDER BY ordinal (not the expression) — a bound :tz appears twice and Postgres
                // treats each as a distinct parameter, so repeating the expression fails GROUP-BY matching.
                "SELECT DATE(b.completed_at AT TIME ZONE :tz) AS d, COALESCE(SUM($INCOME), 0), COUNT(*) " +
                    "$FROM_COMPLETED GROUP BY 1 ORDER BY 1",
            ).bind(masterId, from, to).setParameter("tz", zoneId).resultList as List<Array<Any>>
        ).map { DayIncome(asLocalDate(it[0]), (it[1] as Number).toLong(), (it[2] as Number).toInt()) }

    /** Realized service income grouped by calendar month (UTC), keyed "YYYY-MM" — for the P&L trend sparkline. */
    @Suppress("UNCHECKED_CAST")
    fun incomeByMonth(masterId: UUID, from: Instant, to: Instant): Map<String, Long> =
        (
            em.createNativeQuery(
                "SELECT to_char(date_trunc('month', b.completed_at), 'YYYY-MM') AS m, COALESCE(SUM($INCOME), 0) " +
                    "$FROM_COMPLETED GROUP BY 1",
            ).bind(masterId, from, to).resultList as List<Array<Any>>
        ).associate { (it[0] as String) to (it[1] as Number).toLong() }

    /** Retail income grouped by calendar month (UTC), keyed "YYYY-MM" — for the P&L trend sparkline. */
    @Suppress("UNCHECKED_CAST")
    fun retailByMonth(masterId: UUID, from: Instant, to: Instant): Map<String, Long> =
        (
            em.createNativeQuery(
                "SELECT to_char(date_trunc('month', sold_at), 'YYYY-MM') AS m, COALESCE(SUM(total_kopecks), 0) " +
                    "FROM retail_sales WHERE master_id = :masterId AND sold_at >= :from AND sold_at < :to GROUP BY 1",
            ).bind(masterId, from, to).resultList as List<Array<Any>>
        ).associate { (it[0] as String) to (it[1] as Number).toLong() }

    /** Per-booking realized service-income lines for the master over `[from, to)` (for the operations journal). */
    @Suppress("UNCHECKED_CAST")
    fun incomeLineItems(masterId: UUID, from: Instant, to: Instant): List<MoneyLine> =
        (
            em.createNativeQuery("SELECT b.id, b.completed_at, $INCOME $FROM_COMPLETED ORDER BY b.completed_at DESC")
                .bind(masterId, from, to).resultList as List<Array<Any>>
        ).map { MoneyLine(it[0] as UUID, asInstant(it[1]), (it[2] as Number).toLong()) }

    /** Per-sale retail-income lines for the master over `[from, to)` (by `sold_at`, for the operations journal). */
    @Suppress("UNCHECKED_CAST")
    fun retailLineItems(masterId: UUID, from: Instant, to: Instant): List<MoneyLine> =
        (
            em.createNativeQuery(
                "SELECT id, sold_at, total_kopecks FROM retail_sales " +
                    "WHERE master_id = :masterId AND sold_at >= :from AND sold_at < :to ORDER BY sold_at DESC",
            ).bind(masterId, from, to).resultList as List<Array<Any>>
        ).map { MoneyLine(it[0] as UUID, asInstant(it[1]), (it[2] as Number).toLong()) }

    /** Realized income per primary `service_id` for the master over `[from, to)`. */
    @Suppress("UNCHECKED_CAST")
    fun incomeByService(masterId: UUID, from: Instant, to: Instant): Map<UUID, Long> =
        (
            em.createNativeQuery(
                "SELECT b.service_id, COALESCE(SUM($INCOME), 0) $FROM_COMPLETED " +
                    "AND b.service_id IS NOT NULL GROUP BY b.service_id",
            ).bind(masterId, from, to).resultList as List<Array<Any>>
        ).associate { (it[0] as UUID) to (it[1] as Number).toLong() }

    private fun jakarta.persistence.Query.bind(masterId: UUID, from: Instant, to: Instant) =
        setParameter("masterId", masterId).setParameter("from", from).setParameter("to", to)

    private fun jakarta.persistence.Query.bindStaff(salonMasterId: UUID, from: Instant, to: Instant) =
        setParameter("salonMasterId", salonMasterId).setParameter("from", from).setParameter("to", to)

    private fun asInstant(v: Any): Instant = when (v) {
        is Instant -> v
        is java.sql.Timestamp -> v.toInstant()
        is java.time.OffsetDateTime -> v.toInstant()
        else -> error("Unexpected TIMESTAMP type ${v::class}")
    }

    private fun asLocalDate(v: Any): LocalDate = when (v) {
        is LocalDate -> v
        is java.sql.Date -> v.toLocalDate()
        else -> error("Unexpected DATE type ${v::class}")
    }

    private companion object {
        /** Captured deposit if present, else gross snapshot net of discount. */
        const val INCOME =
            "COALESCE(p.captured_amount_kopecks, b.service_price_snapshot_kopecks - b.discount_amount_kopecks)"

        const val FROM_COMPLETED =
            "FROM bookings b " +
                "LEFT JOIN payments p ON p.booking_id = b.id AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT' " +
                "WHERE b.master_id = :masterId AND b.status = 'COMPLETED' " +
                "AND b.completed_at >= :from AND b.completed_at < :to"

        /** Same blend as [FROM_COMPLETED] but keyed on the staff member (`salon_master_id`). */
        const val FROM_COMPLETED_STAFF =
            "FROM bookings b " +
                "LEFT JOIN payments p ON p.booking_id = b.id AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT' " +
                "WHERE b.salon_master_id = :salonMasterId AND b.status = 'COMPLETED' " +
                "AND b.completed_at >= :from AND b.completed_at < :to"
    }
}

/** One day's realized income for a master. `incomeKopecks` in kopecks (Long). */
data class DayIncome(val date: LocalDate, val incomeKopecks: Long, val completedCount: Int)

/** One money line for the operations journal: source row id, when it occurred, amount (kopecks, Long). */
data class MoneyLine(val refId: UUID, val occurredAt: Instant, val amountKopecks: Long)
