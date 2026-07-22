package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.enums.TaxStatus
import com.qleex.seo.repository.LandingAggregateRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Real-Postgres contract for the SEO landing aggregates. These are native
 * queries using `percentile_cont ... WITHIN GROUP ... FILTER`, `EXISTS` on
 * `master_services.category`, a weighted rating fold over the denormalized
 * `avg_rating`/`review_count` columns, and case-insensitive name folding —
 * none of which a mocked repository can prove.
 *
 * Also pins the visibility predicate: it MUST agree with
 * [com.qleex.masters.MasterVisibilityPolicy] / `MasterProfileRepository.searchMasters`,
 * or a landing advertises "12 мастеров" over a catalog that shows 9.
 */
class LandingAggregateIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var landingAggregateRepository: LandingAggregateRepository

    @Autowired
    lateinit var bookingRepository: BookingRepository

    private fun newMaster(
        name: String,
        city: String = "Москва",
        status: UserStatus = UserStatus.ACTIVE,
        active: Boolean = true,
        moderation: MasterModerationStatus = MasterModerationStatus.APPROVED,
        tax: TaxStatus = TaxStatus.NOT_SET,
        rating: BigDecimal? = null,
        reviews: Int = 0,
    ): MasterProfile {
        val user = userRepository.save(
            User(role = Role.MASTER, accountContext = AccountContext.MASTER).apply { this.status = status },
        )
        return masterProfileRepository.save(
            MasterProfile(user = user, displayName = name, city = city).apply {
                isActive = active
                moderationStatus = moderation
                taxStatus = tax
                avgRating = rating
                reviewCount = reviews
            },
        )
    }

    private fun newService(
        master: MasterProfile,
        name: String,
        kopecks: Long,
        category: ServiceCategory?,
        active: Boolean = true,
    ): MasterService = masterServiceRepository.save(
        MasterService(
            master = master,
            name = name,
            priceKopecks = kopecks,
            durationMinutes = 60,
            category = category,
        ).apply { isActive = active },
    )

    // ── visibility predicate ──────────────────────────────────────────────────

    @Test
    fun `only publicly visible masters are counted`() {
        val visible = newMaster("Видимая")
        newService(visible, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        val banned = newMaster("Забаненная", status = UserStatus.BANNED)
        newService(banned, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        val deactivated = newMaster("Выключенная", active = false)
        newService(deactivated, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        val pending = newMaster("На модерации", moderation = MasterModerationStatus.PENDING)
        newService(pending, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        val supply = landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false)
        assertEquals(1L, supply.getMasterCount())

        // The hidden masters' cheaper prices must not leak into «от X ₽» either.
        val prices = landingAggregateRepository.aggregatePrices("Москва", "HAIRCUTS", false)
        assertEquals(200_000L, prices.getMinPriceKopecks())
        assertEquals(1L, prices.getServiceCount())
    }

    @Test
    fun `tax gate hides undeclared masters only when it is on`() {
        val declared = newMaster("НПД", tax = TaxStatus.NPD)
        newService(declared, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)
        val undeclared = newMaster("Без статуса", tax = TaxStatus.NOT_SET)
        newService(undeclared, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        assertEquals(2L, landingAggregateRepository.aggregateSupply("Москва", null, false).getMasterCount())
        assertEquals(1L, landingAggregateRepository.aggregateSupply("Москва", null, true).getMasterCount())
    }

    // ── city × category scoping ───────────────────────────────────────────────

    @Test
    fun `city and category narrow independently`() {
        val moscowHair = newMaster("Мск волосы")
        newService(moscowHair, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        val moscowNails = newMaster("Мск ногти")
        newService(moscowNails, "Маникюр", 150_000L, ServiceCategory.MANICURE)

        val spbHair = newMaster("Спб волосы", city = "Санкт-Петербург")
        newService(spbHair, "Стрижка", 180_000L, ServiceCategory.HAIRCUTS)

        assertEquals(2L, landingAggregateRepository.aggregateSupply("Москва", null, false).getMasterCount())
        assertEquals(1L, landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false).getMasterCount())
        assertEquals(1L, landingAggregateRepository.aggregateSupply("Санкт-Петербург", "HAIRCUTS", false).getMasterCount())
        assertEquals(2L, landingAggregateRepository.aggregateSupply(null, "HAIRCUTS", false).getMasterCount())
        assertEquals(3L, landingAggregateRepository.aggregateSupply(null, null, false).getMasterCount())
    }

    @Test
    fun `city match is case and registry insensitive`() {
        val m = newMaster("Мск", city = "москва")
        newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        assertEquals(1L, landingAggregateRepository.aggregateSupply("Москва", null, false).getMasterCount())
    }

    @Test
    fun `a master counts once for the category even with several matching services`() {
        val m = newMaster("Много услуг")
        newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)
        newService(m, "Укладка", 300_000L, ServiceCategory.HAIRCUTS)

        assertEquals(1L, landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false).getMasterCount())
        assertEquals(2L, landingAggregateRepository.aggregatePrices("Москва", "HAIRCUTS", false).getServiceCount())
    }

    @Test
    fun `inactive services do not create supply`() {
        val m = newMaster("Скрытая услуга")
        newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS, active = false)

        assertEquals(0L, landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false).getMasterCount())
        assertEquals(0L, landingAggregateRepository.aggregatePrices("Москва", "HAIRCUTS", false).getServiceCount())
    }

    // ── completed-bookings counter ────────────────────────────────────────────
    //
    // The «N записей» trust counter. Everything below is a claim that a mocked
    // repository cannot make: the status predicate, the window boundary, the
    // visibility join and the per-booking category resolution are all SQL.

    private var bookingSlot = 0L

    /**
     * One booking, [daysAgo] days back. `startsAt` is spaced per call because
     * `bookings` carries an `EXCLUDE USING gist` anti-double-booking constraint
     * over (master_id, [starts_at, ends_at)) for every non-CANCELLED row.
     */
    private fun newBooking(
        master: MasterProfile,
        service: MasterService,
        status: BookingStatus,
        daysAgo: Long,
        completed: Boolean = status == BookingStatus.COMPLETED,
    ): Booking {
        val client = userRepository.save(User(role = Role.CLIENT, accountContext = AccountContext.CLIENT))
        val slot = bookingSlot++
        val startsAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS).minusSeconds(slot * 7_200)
        return bookingRepository.save(
            Booking(
                client = client,
                master = master,
                service = service,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3_600),
                status = status,
            ).apply {
                // `bookings.booking_number` is UNIQUE (uq_booking_number) with a DB default off
                // booking_number_seq — but the entity persists its Kotlin default of 0 explicitly,
                // so every fixture row would collide on 0 after the first. Assign a per-test-unique
                // number (JUnit's PER_METHOD lifecycle resets `bookingSlot` each test; cleanDatabase
                // truncates the table between tests).
                bookingNumber = slot + 1
                if (completed) completedAt = startsAt.plusSeconds(3_600)
            },
        )
    }

    private fun countSince(city: String?, category: String?, days: Long = 90, requireTax: Boolean = false): Long =
        landingAggregateRepository.countCompletedBookings(
            city,
            category,
            requireTax,
            Instant.now().minus(days, ChronoUnit.DAYS),
        )

    @Test
    fun `only COMPLETED bookings are counted - a cancellation or a no-show cannot inflate the figure`() {
        val m = newMaster("Мастер")
        val s = newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 5)
        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 6)
        newBooking(m, s, BookingStatus.CANCELLED, daysAgo = 7)
        newBooking(m, s, BookingStatus.NO_SHOW, daysAgo = 8)
        newBooking(m, s, BookingStatus.PENDING, daysAgo = 9)
        newBooking(m, s, BookingStatus.CONFIRMED, daysAgo = 10)
        newBooking(m, s, BookingStatus.CLIENT_ARRIVED, daysAgo = 11)

        assertEquals(2L, countSince("Москва", null))
    }

    @Test
    fun `a COMPLETED row with no completed_at cannot slip past the window predicate`() {
        val m = newMaster("Мастер")
        val s = newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 3, completed = false)

        assertEquals(0L, countSince("Москва", null))
    }

    @Test
    fun `the window is a boundary, not a suggestion - older visits drop out`() {
        val m = newMaster("Мастер")
        val s = newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)

        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 10)
        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 89)
        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 200)

        assertEquals(2L, countSince("Москва", null, days = 90))
        // …and the same data over a wider window proves nothing was lost, only excluded.
        assertEquals(3L, countSince("Москва", null, days = 365))
    }

    @Test
    fun `visits belonging to a master the catalog hides are not counted`() {
        val visible = newMaster("Видимая")
        newBooking(visible, newService(visible, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        val banned = newMaster("Забаненная", status = UserStatus.BANNED)
        newBooking(banned, newService(banned, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        val hidden = newMaster("Выключенная", active = false)
        newBooking(hidden, newService(hidden, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        val pending = newMaster("На модерации", moderation = MasterModerationStatus.PENDING)
        newBooking(pending, newService(pending, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        assertEquals(1L, countSince("Москва", null))
        assertEquals(1L, countSince(null, null))
    }

    @Test
    fun `tax gate applies to the counter too, or the number outruns the catalog`() {
        val declared = newMaster("НПД", tax = TaxStatus.NPD)
        newBooking(declared, newService(declared, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)
        val undeclared = newMaster("Без статуса", tax = TaxStatus.NOT_SET)
        newBooking(undeclared, newService(undeclared, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        assertEquals(2L, countSince("Москва", null, requireTax = false))
        assertEquals(1L, countSince("Москва", null, requireTax = true))
    }

    @Test
    fun `category is resolved from the booked service, not from what the master offers today`() {
        val m = newMaster("Универсал")
        val hair = newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)
        val nails = newService(m, "Маникюр", 150_000L, ServiceCategory.MANICURE)

        newBooking(m, hair, BookingStatus.COMPLETED, daysAgo = 4)
        newBooking(m, hair, BookingStatus.COMPLETED, daysAgo = 5)
        newBooking(m, nails, BookingStatus.COMPLETED, daysAgo = 6)

        // Not "this master offers HAIRCUTS, so all 3 of their visits count".
        assertEquals(2L, countSince("Москва", "HAIRCUTS"))
        assertEquals(1L, countSince("Москва", "MANICURE"))
        assertEquals(3L, countSince("Москва", null))
    }

    @Test
    fun `soft-deleting the service afterwards does not un-happen the visit`() {
        val m = newMaster("Мастер")
        val s = newService(m, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS)
        newBooking(m, s, BookingStatus.COMPLETED, daysAgo = 4)

        s.isActive = false
        masterServiceRepository.save(s)

        // Supply drops to zero — the master no longer sells it…
        assertEquals(0L, landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false).getMasterCount())
        // …but the completed visit is a historical fact and stays counted.
        assertEquals(1L, countSince("Москва", "HAIRCUTS"))
    }

    @Test
    fun `city narrows the counter independently of category`() {
        val moscow = newMaster("Мск")
        newBooking(moscow, newService(moscow, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)
        val spb = newMaster("Спб", city = "Санкт-Петербург")
        newBooking(spb, newService(spb, "Стрижка", 200_000L, ServiceCategory.HAIRCUTS), BookingStatus.COMPLETED, 4)

        assertEquals(1L, countSince("Москва", null))
        assertEquals(1L, countSince("Санкт-Петербург", null))
        assertEquals(2L, countSince(null, null))
    }

    @Test
    fun `an empty scope counts zero rather than failing`() {
        assertEquals(0L, countSince("Сочи", "TATTOO"))
    }

    // ── zero supply ───────────────────────────────────────────────────────────

    @Test
    fun `empty scope returns a zero row rather than no row`() {
        val supply = landingAggregateRepository.aggregateSupply("Сочи", "TATTOO", false)
        assertEquals(0L, supply.getMasterCount())
        assertEquals(0L, supply.getReviewCount())
        assertNull(supply.getAvgRating())

        val prices = landingAggregateRepository.aggregatePrices("Сочи", "TATTOO", false)
        assertEquals(0L, prices.getServiceCount())
        assertNull(prices.getMinPriceKopecks())
        assertNull(prices.getMedianPriceKopecks())

        assertEquals(emptyList<Any>(), landingAggregateRepository.topServices("Сочи", "TATTOO", false, 8))
    }

    // ── price aggregates ──────────────────────────────────────────────────────

    @Test
    fun `min and median ignore zero-priced -on request- services`() {
        val m = newMaster("Прайс")
        newService(m, "По запросу", 0L, ServiceCategory.HAIRCUTS)
        newService(m, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)
        newService(m, "Окрашивание", 300_000L, ServiceCategory.HAIRCUTS)
        newService(m, "Уход", 500_000L, ServiceCategory.HAIRCUTS)

        val prices = landingAggregateRepository.aggregatePrices("Москва", "HAIRCUTS", false)

        // serviceCount still counts everything the master offers…
        assertEquals(4L, prices.getServiceCount())
        // …but «от X ₽» must not read "от 0 ₽" off a price-on-request row.
        assertEquals(100_000L, prices.getMinPriceKopecks())
        assertEquals(300_000L, prices.getMedianPriceKopecks())
    }

    @Test
    fun `median interpolates across an even number of priced services`() {
        val m = newMaster("Медиана")
        newService(m, "A", 100_000L, ServiceCategory.MANICURE)
        newService(m, "B", 200_000L, ServiceCategory.MANICURE)

        assertEquals(150_000L, landingAggregateRepository.aggregatePrices("Москва", "MANICURE", false).getMedianPriceKopecks())
    }

    // ── review signal ─────────────────────────────────────────────────────────

    @Test
    fun `rating is weighted by review count not a flat average of averages`() {
        val many = newMaster("Много отзывов", rating = BigDecimal("5.00"), reviews = 90)
        newService(many, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)
        val few = newMaster("Мало отзывов", rating = BigDecimal("1.00"), reviews = 10)
        newService(few, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        val supply = landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false)

        assertEquals(100L, supply.getReviewCount())
        // Flat average of averages would be 3.00; weighted is (5*90 + 1*10)/100 = 4.60.
        assertEquals(0, BigDecimal("4.60").compareTo(supply.getAvgRating()!!.setScale(2)))
    }

    @Test
    fun `masters without reviews neither drag the average nor fabricate one`() {
        val rated = newMaster("С отзывами", rating = BigDecimal("4.00"), reviews = 5)
        newService(rated, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)
        val unrated = newMaster("Без отзывов")
        newService(unrated, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        val supply = landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false)

        assertEquals(2L, supply.getMasterCount())
        assertEquals(5L, supply.getReviewCount())
        assertEquals(0, BigDecimal("4.00").compareTo(supply.getAvgRating()!!.setScale(2)))
    }

    @Test
    fun `a scope with masters but no reviews yields a null rating`() {
        val m = newMaster("Новичок")
        newService(m, "Стрижка", 100_000L, ServiceCategory.HAIRCUTS)

        assertNull(landingAggregateRepository.aggregateSupply("Москва", "HAIRCUTS", false).getAvgRating())
    }

    // ── top services ──────────────────────────────────────────────────────────

    @Test
    fun `top services fold on normalized name and rank by distinct master supply`() {
        val a = newMaster("A")
        val b = newMaster("B")
        val c = newMaster("C")
        // Same service, three spellings — must collapse into one row of 3 masters.
        newService(a, "Женская стрижка", 300_000L, ServiceCategory.HAIRCUTS)
        newService(b, "женская стрижка", 200_000L, ServiceCategory.HAIRCUTS)
        newService(c, "  Женская Стрижка  ", 250_000L, ServiceCategory.HAIRCUTS)
        // A rarer service.
        newService(a, "Мелирование", 400_000L, ServiceCategory.HAIRCUTS)

        val top = landingAggregateRepository.topServices("Москва", "HAIRCUTS", false, 8)

        assertEquals(2, top.size)
        assertEquals(3L, top[0].getMasterCount())
        assertEquals(200_000L, top[0].getMinPriceKopecks())
        assertEquals("Мелирование", top[1].getName())
        assertEquals(1L, top[1].getMasterCount())
    }

    @Test
    fun `top services respects the limit`() {
        val m = newMaster("Много")
        repeat(5) { newService(m, "Услуга $it", 100_000L, ServiceCategory.MASSAGE) }

        assertEquals(3, landingAggregateRepository.topServices("Москва", "MASSAGE", false, 3).size)
    }

    @Test
    fun `top services obey the same visibility predicate as the counts`() {
        val hidden = newMaster("Забанен", status = UserStatus.BANNED)
        newService(hidden, "Тайная услуга", 100_000L, ServiceCategory.MASSAGE)

        assertEquals(emptyList<Any>(), landingAggregateRepository.topServices("Москва", "MASSAGE", false, 8))
    }
}
