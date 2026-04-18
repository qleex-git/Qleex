package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.BoundingBox
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonSearchProjection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class SalonCatalogSearchServiceTest {

    @Mock lateinit var repository: SalonRepository

    private lateinit var service: SalonCatalogSearchService

    @org.junit.jupiter.api.BeforeEach
    fun setUp() {
        service = SalonCatalogSearchService(repository)
    }

    private fun projection(
        name: String = "Rose",
        distance: Double? = null,
    ): SalonSearchProjection = object : SalonSearchProjection {
        override fun getId() = UUID.randomUUID()
        override fun getName() = name
        override fun getLogoUrl() = null
        override fun getPrimaryColor() = "#000"
        override fun getDescription() = null
        override fun getCity() = "Moscow"
        override fun getAddress() = "Москва, Тверская 7"
        override fun getShortAddress() = "Тверская 7"
        override fun getLandmark() = "Рядом с м. Тверская"
        override fun getLatitude() = 55.7650
        override fun getLongitude() = 37.6050
        override fun getPrecisionLevel() = "EXACT"
        override fun getMasterCount() = 5
        override fun getAvgRating() = 4.5
        override fun getReviewCount() = 10L
        override fun getCreatedAt() = Instant.parse("2026-04-18T10:00:00Z")
        override fun getDistanceMeters() = distance
    }

    @Test
    fun `search happy path returns items total truncated=false`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = any(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
            ),
        ).thenReturn(listOf(projection(), projection("Lily")))
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(2L)

        val result = service.search(query = "rose", limit = 200)

        assertEquals(2, result.items.size)
        assertEquals(2L, result.total)
        assertFalse(result.truncated)
    }

    @Test
    fun `truncated when total exceeds returned page`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = any(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
            ),
        ).thenReturn(List(500) { projection() })
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(1200L)

        val result = service.search(limit = 500)

        assertEquals(500, result.items.size)
        assertEquals(1200L, result.total)
        assertTrue(result.truncated)
    }

    @Test
    fun `limit caps at MAX_RESULTS`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = any(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = eq(500), offset = any(),
            ),
        ).thenReturn(emptyList())
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(0L)

        service.search(limit = 99_999)

        verify(repository).searchSalons(
            query = isNull(), city = isNull(), sort = eq("DEFAULT"),
            minRating = isNull(),
            lat = isNull(), lng = isNull(), radiusMeters = isNull(),
            bboxMinLat = isNull(), bboxMinLng = isNull(),
            bboxMaxLat = isNull(), bboxMaxLng = isNull(),
            limit = eq(500), offset = eq(0),
        )
    }

    @Test
    fun `unpaired lat lng rejected`() {
        assertThrows<BusinessRuleException> {
            service.search(lat = 55.7, lng = null)
        }
    }

    @Test
    fun `unknown sort collapses to DEFAULT`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = eq("DEFAULT"), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
            ),
        ).thenReturn(emptyList())
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(0L)

        service.search(sort = "RANDOM_INJECTION")

        verify(repository).searchSalons(
            query = isNull(), city = isNull(), sort = eq("DEFAULT"),
            minRating = isNull(),
            lat = isNull(), lng = isNull(), radiusMeters = isNull(),
            bboxMinLat = isNull(), bboxMinLng = isNull(),
            bboxMaxLat = isNull(), bboxMaxLng = isNull(),
            limit = eq(500), offset = eq(0),
        )
    }

    @Test
    fun `DISTANCE sort without coords falls back to DEFAULT`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = eq("DEFAULT"), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
            ),
        ).thenReturn(emptyList())
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(0L)

        service.search(sort = "DISTANCE", lat = null, lng = null)

        verify(repository).searchSalons(
            query = isNull(), city = isNull(), sort = eq("DEFAULT"),
            minRating = isNull(),
            lat = isNull(), lng = isNull(), radiusMeters = isNull(),
            bboxMinLat = isNull(), bboxMinLng = isNull(),
            bboxMaxLat = isNull(), bboxMaxLng = isNull(),
            limit = eq(500), offset = eq(0),
        )
    }

    @Test
    fun `bbox propagated to repository call`() {
        whenever(
            repository.searchSalons(
                query = anyOrNull(), city = anyOrNull(), sort = any(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(), radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
                limit = any(), offset = any(),
            ),
        ).thenReturn(emptyList())
        whenever(
            repository.countSearchSalons(
                query = anyOrNull(), city = anyOrNull(), minRating = anyOrNull(),
                lat = anyOrNull(), lng = anyOrNull(),
                radiusMeters = anyOrNull(),
                bboxMinLat = anyOrNull(), bboxMinLng = anyOrNull(),
                bboxMaxLat = anyOrNull(), bboxMaxLng = anyOrNull(),
            ),
        ).thenReturn(0L)

        val bbox = BoundingBox(minLat = 55.5, minLng = 37.4, maxLat = 55.8, maxLng = 37.8)
        service.search(bbox = bbox)

        verify(repository).searchSalons(
            query = isNull(), city = isNull(), sort = eq("DEFAULT"),
            minRating = isNull(),
            lat = isNull(), lng = isNull(), radiusMeters = isNull(),
            bboxMinLat = eq(55.5), bboxMinLng = eq(37.4),
            bboxMaxLat = eq(55.8), bboxMaxLng = eq(37.8),
            limit = eq(500), offset = eq(0),
        )
    }

    @Test
    fun `negative offset rejected`() {
        assertThrows<BusinessRuleException> { service.search(offset = -1) }
    }
}
