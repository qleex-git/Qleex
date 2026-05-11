package com.qleex.admin

import com.qleex.admin.dto.LocationQualityKind
import com.qleex.auth.AccountContext
import com.qleex.location.ArrivalReadinessService
import com.qleex.location.ListingConsistencyService
import com.qleex.location.LocationQualityService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.data.domain.PageImpl
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@ExtendWith(MockitoExtension::class)
class AdminLocationQualityServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var salonRepository: SalonRepository

    private val now = Instant.parse("2026-04-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private lateinit var service: AdminLocationQualityService

    @BeforeEach
    fun setUp() {
        val arrival = ArrivalReadinessService(clock)
        val listing = ListingConsistencyService(clock)
        val quality = LocationQualityService(clock, arrival, listing)
        service = AdminLocationQualityService(masterProfileRepository, salonRepository, quality)
    }

    private fun highQualityMaster(): MasterProfile = makeMaster(
        precision = PrecisionLevel.EXACT,
        source = GeoSource.GEOCODER,
        updatedAt = now,
        landmark = "Рядом с м. Тверская",
        accessNotes = mapOf<String, Any?>(
            "entrance" to "3", "apartment" to "45", "floor" to "5",
            "intercom" to "4521", "parking" to "во дворе", "comment" to "х",
        ),
        city = "Moscow",
    )

    private fun lowQualityMaster(): MasterProfile = makeMaster(
        precision = PrecisionLevel.NONE,
        source = null,
        updatedAt = null,
        landmark = null,
        accessNotes = null,
        city = "Moscow",
    )

    private fun makeMaster(
        precision: PrecisionLevel,
        source: GeoSource?,
        updatedAt: Instant?,
        landmark: String?,
        accessNotes: Map<String, Any?>?,
        city: String,
    ): MasterProfile {
        val owner = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val p = MasterProfile(
            user = owner,
            displayName = "M",
            city = city,
            precisionLevel = precision,
            geoSource = source,
            geoUpdatedAt = updatedAt,
            accessNotes = accessNotes,
            landmark = landmark,
            latitude = if (precision != PrecisionLevel.NONE) 55.7650 else null,
            longitude = if (precision != PrecisionLevel.NONE) 37.6050 else null,
            address = if (precision != PrecisionLevel.NONE) "Москва" else null,
            confidence = 1.0,
        )
        val f = MasterProfile::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(p, java.util.UUID.randomUUID())
        return p
    }

    @Test
    fun `listLowQuality returns profiles below threshold sorted by score asc`() {
        val high = highQualityMaster()
        val low = lowQualityMaster()
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(high, low)))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 60)

        assertTrue(page.items.all { it.score < 60 })
        assertTrue(page.items.isNotEmpty())
        // Worst-first.
        for (i in 1 until page.items.size) {
            assertTrue(page.items[i - 1].score <= page.items[i].score)
        }
    }

    @Test
    fun `threshold 100 excludes only perfect-score rows`() {
        // Filter is strict `< threshold`; a profile scoring exactly 100 is
        // by definition not "low quality" and stays out of the dashboard.
        whenever(masterProfileRepository.findAllByIsActiveTrue(any()))
            .thenReturn(PageImpl(listOf(highQualityMaster(), lowQualityMaster())))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 100)

        assertEquals(1L, page.total)
        assertTrue(page.items.all { it.score < 100 })
    }

    @Test
    fun `threshold 0 returns empty`() {
        whenever(masterProfileRepository.findAllByIsActiveTrue(any()))
            .thenReturn(PageImpl(listOf(highQualityMaster(), lowQualityMaster())))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 0)

        assertTrue(page.items.isEmpty())
        assertEquals(0L, page.total)
        assertFalse(page.truncated)
    }

    @Test
    fun `city filter is case-insensitive`() {
        val mskLow = makeMaster(
            precision = PrecisionLevel.NONE, source = null, updatedAt = null,
            landmark = null, accessNotes = null, city = "Moscow",
        )
        val spbLow = makeMaster(
            precision = PrecisionLevel.NONE, source = null, updatedAt = null,
            landmark = null, accessNotes = null, city = "Saint Petersburg",
        )
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(mskLow, spbLow)))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 100, city = "moscow")

        assertEquals(1L, page.total)
        assertEquals(LocationQualityKind.MASTER, page.items[0].kind)
        assertEquals("Moscow", page.items[0].city)
    }

    @Test
    fun `kind filter excludes the other type`() {
        // With kind=SALON the service never queries masters — stubbing
        // masterProfileRepository would trip UnnecessaryStubbingException.
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 100, kind = LocationQualityKind.SALON)

        assertEquals(0L, page.total)
    }

    @Test
    fun `salon with no coordinates is flagged`() {
        val owner = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val salon = Salon(
            name = "Empty salon",
            owner = owner,
            city = "Moscow",
            precisionLevel = PrecisionLevel.NONE,
        )
        val f = Salon::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(salon, java.util.UUID.randomUUID())

        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(salon)))

        val page = service.listLowQuality(threshold = 60)

        assertEquals(1L, page.total)
        assertEquals(LocationQualityKind.SALON, page.items[0].kind)
        // Listing consistency populated for salons (unlike masters).
        assertTrue(page.items[0].listingConsistency != null)
    }

    @Test
    fun `stale master over 180 days ends up below threshold`() {
        val stale = makeMaster(
            precision = PrecisionLevel.EXACT, source = GeoSource.GEOCODER,
            updatedAt = now.minus(Duration.ofDays(300)), landmark = "X",
            accessNotes = mapOf("entrance" to "1"), city = "Moscow",
        )
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(stale)))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 100)

        // Recency weight (15) is zero when >365d old, partial otherwise.
        // 300d past — recency=4, so total should be clearly below 100 but
        // present in the result set.
        assertTrue(page.items.any { it.score < 100 })
    }

    @Test
    fun `limit caps the returned page size`() {
        whenever(masterProfileRepository.findAllByIsActiveTrue(any()))
            .thenReturn(PageImpl(List(5) { lowQualityMaster() }))
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        val page = service.listLowQuality(threshold = 100, limit = 2)

        assertEquals(2, page.items.size)
        assertEquals(5L, page.total)
        assertTrue(page.truncated)
    }

    @Test
    fun `threshold out of range rejected`() {
        assertThrows<IllegalArgumentException> { service.listLowQuality(threshold = -1) }
        assertThrows<IllegalArgumentException> { service.listLowQuality(threshold = 101) }
    }

    @Test
    fun `negative offset rejected`() {
        assertThrows<IllegalArgumentException> { service.listLowQuality(offset = -1) }
    }
}
