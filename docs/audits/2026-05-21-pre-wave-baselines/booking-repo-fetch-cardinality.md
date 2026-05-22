# B5 BookingRepository fetch cardinality decision

Captured 2026-05-21 by Explore agent reading caller code through `toNotificationData()`.

## Cardinality table (all 3 methods identical)

| Association | Type | Source |
|---|---|---|
| `booking.service` | ToOne | `@ManyToOne` `Booking.kt:44` |
| `booking.master` | ToOne | `@ManyToOne` `Booking.kt:40` |
| `booking.master.user` | ToOne | `@OneToOne` `MasterProfile.kt:29` |
| `booking.client` | ToOne | `@ManyToOne` `Booking.kt:36` |
| **`booking.serviceItems`** | **ToMany** | **`@OneToMany` `Booking.kt:155`** |

## Methods touched

1. `findByStatusAndEndsAtBefore(status, cutoff, Pageable)` — `BookingRepository.kt:124`, called by `AutoBookingLifecycleScheduler.markAutoNoShows()`
2. `findConfirmedNeedingArrivalReminder(cutoff, Pageable)` — `BookingRepository.kt:408`, called by `AutoBookingLifecycleScheduler.sendArrivalReminders()`
3. `findArrivedForAutoComplete(cutoff, Pageable)` — `BookingRepository.kt:420`, called by `AutoBookingLifecycleScheduler.autoCompleteFromArrived()`

All three read identical association set in `booking.toNotificationData()`.

## Decision: two-query pattern для всех 3 методов

### Rationale

`JOIN FETCH` collection (`serviceItems`) с `Pageable` запускает Hibernate HHH warning + in-memory pagination после fetching всех matching rows (cartesian product). Это превращает scheduler tick из "200 rows in DB" в "200 × avg_items_per_booking rows в memory before paginate".

`@EntityGraph` с ToMany имеет ту же проблему (Hibernate под капотом превращает в JOIN FETCH).

### Pattern

```kotlin
// 1) Root query with EntityGraph for ToOne associations only (safe with Pageable)
@EntityGraph(
    attributePaths = ["service", "master", "master.user", "client"],
    type = EntityGraph.EntityGraphType.LOAD
)
@Query("SELECT b FROM Booking b WHERE b.status = :status AND b.endsAt < :cutoff ORDER BY b.endsAt ASC")
fun findByStatusAndEndsAtBefore(
    @Param("status") status: BookingStatus,
    @Param("cutoff") cutoff: Instant,
    pageable: Pageable,
): List<Booking>

// 2) Batch-load ToMany in second query
@Query("SELECT i FROM BookingServiceItem i WHERE i.booking.id IN :bookingIds")
fun findAllByBookingIdIn(@Param("bookingIds") bookingIds: List<UUID>): List<BookingServiceItem>
```

### Service-level helper

```kotlin
fun fetchLifecycleBookingsWithItems(pageable: Pageable, status: BookingStatus, cutoff: Instant): List<Booking> {
    val bookings = bookingRepository.findByStatusAndEndsAtBefore(status, cutoff, pageable)
    if (bookings.isEmpty()) return bookings
    val items = bookingRepository.findAllByBookingIdIn(bookings.mapNotNull { it.id })
    // Eagerly populate the lazy collection by grouping
    items.groupBy { it.booking.id }.forEach { (bookingId, items) ->
        // populate via setter or by ensuring Hibernate sees the loaded items
    }
    return bookings
}
```

Альтернатива: populate via Hibernate persistence context (since both queries в одной transaction, second query auto-populates lazy collection if `@Fetch(FetchMode.SUBSELECT)` declared on `serviceItems`).

**Simplest production pattern:** annotate `serviceItems` with `@Fetch(FetchMode.SUBSELECT)`. Then first query loads bookings (with ToOne via EntityGraph), Hibernate автоматически SUBSELECT'ит `serviceItems` для всех booked в одном дополнительном запросе. Total = 2 queries instead of 1+N.

## Wave 2a implementation note

Apply `@Fetch(FetchMode.SUBSELECT)` на `booking.serviceItems` в `Booking.kt:155`. Это single-line change который дает correct two-query behavior без рефакторинга scheduler кода. Combine with `@EntityGraph(attributePaths=["service","master","master.user","client"], type=LOAD)` на 3 repository методах.

**Risk:** SUBSELECT affects all queries that load Booking entities — может slightly increase queries for endpoints that fetch single booking без serviceItems usage. Mitigation: profile staging perf before/after; if regression detected, switch to explicit two-query pattern.
