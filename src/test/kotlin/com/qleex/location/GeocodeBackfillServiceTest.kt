package com.qleex.location

import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.SalonService
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.domain.Pageable
import java.util.UUID

class GeocodeBackfillServiceTest {

    private val geocoder = mock<AddressGeocodingService>()
    private val masterRepo = mock<MasterProfileRepository>()
    private val salonRepo = mock<SalonRepository>()
    private val masterService = mock<MasterProfileService>()
    private val salonService = mock<SalonService>()

    private fun props(enabled: Boolean = true, token: String? = "t", backfill: Boolean = true) =
        AddressGeocodingProperties(
            enabled = enabled,
            token = token,
            backfillEnabled = backfill,
            backfillBatchSize = 200,
            backfillRatePerSecond = 0.0, // no throttle in tests
        )

    private fun service(p: AddressGeocodingProperties = props()) =
        GeocodeBackfillService(p, geocoder, masterRepo, salonRepo, masterService, salonService)

    private fun master(id: UUID, addr: String): MasterProfile =
        mock { on { this.id } doReturn id; on { address } doReturn addr }

    private fun salon(id: UUID, addr: String): Salon =
        mock { on { this.id } doReturn id; on { address } doReturn addr }

    private val result = GeocodeResult(55.7, 37.6, PrecisionLevel.EXACT, "f", "k", 1.0)

    @Test
    fun `geocodes coordless masters and persists each`() {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val rows = listOf(master(id1, "адрес 1"), master(id2, "адрес 2"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(rows)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(0)
        whenever(geocoder.geocode(any())).thenReturn(result)
        whenever(masterService.applyBackfilledGeocode(any(), any())).thenReturn(true)

        val r = service().run(BackfillKind.MASTER, limit = 100, dryRun = false)

        assertEquals(2, r.scanned)
        assertEquals(2, r.geocoded)
        assertEquals(0, r.noResult)
        verify(masterService).applyBackfilledGeocode(eq(id1), any())
        verify(masterService).applyBackfilledGeocode(eq(id2), any())
        verify(masterService).evictCatalogCaches() // exactly once, after the batch
    }

    @Test
    fun `dryRun calls DaData but never persists`() {
        val rows = listOf(master(UUID.randomUUID(), "адрес"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(rows)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(1)
        whenever(geocoder.geocode(any())).thenReturn(result)

        val r = service().run(BackfillKind.MASTER, limit = 100, dryRun = true)

        assertEquals(1, r.resolved) // DaData hit counted…
        assertEquals(0, r.geocoded) // …but nothing persisted
        verify(geocoder).geocode(any())
        verify(masterService, never()).applyBackfilledGeocode(any(), any())
        verify(masterService, never()).evictCatalogCaches()
    }

    @Test
    fun `concurrent-write race counts as skipped, not geocoded`() {
        val rows = listOf(master(UUID.randomUUID(), "адрес"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(rows)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(0)
        whenever(geocoder.geocode(any())).thenReturn(result)
        whenever(masterService.applyBackfilledGeocode(any(), any())).thenReturn(false) // coords appeared first

        val r = service().run(BackfillKind.MASTER, limit = 100, dryRun = false)

        assertEquals(1, r.resolved)
        assertEquals(0, r.geocoded)
        assertEquals(1, r.skipped)
        assertEquals(0, r.noResult)
        verify(masterService, never()).evictCatalogCaches()
    }

    @Test
    fun `no DaData result counts as noResult, not geocoded`() {
        val rows = listOf(master(UUID.randomUUID(), "мусорный адрес"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(rows)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(1)
        whenever(geocoder.geocode(any())).thenReturn(null)

        val r = service().run(BackfillKind.MASTER, limit = 100, dryRun = false)

        assertEquals(1, r.scanned)
        assertEquals(0, r.geocoded)
        assertEquals(1, r.noResult)
        verify(masterService, never()).applyBackfilledGeocode(any(), any())
    }

    @Test
    fun `a row that throws is counted failed and does not abort the batch`() {
        val ok = UUID.randomUUID()
        val rows = listOf(master(UUID.randomUUID(), "bad"), master(ok, "good"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(rows)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(0)
        whenever(geocoder.geocode(any()))
            .thenThrow(RuntimeException("boom"))
            .thenReturn(result)
        whenever(masterService.applyBackfilledGeocode(any(), any())).thenReturn(true)

        val r = service().run(BackfillKind.MASTER, limit = 100, dryRun = false)

        assertEquals(2, r.scanned)
        assertEquals(1, r.failed)
        assertEquals(1, r.geocoded)
    }

    @Test
    fun `ALL kind processes masters then salons`() {
        val masters = listOf(master(UUID.randomUUID(), "m"))
        val salons = listOf(salon(UUID.randomUUID(), "s"))
        whenever(masterRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(masters)
        whenever(salonRepo.findCoordlessWithAddress(any<Pageable>())).thenReturn(salons)
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(0)
        whenever(salonRepo.countCoordlessWithAddress()).thenReturn(0)
        whenever(geocoder.geocode(any())).thenReturn(result)
        whenever(masterService.applyBackfilledGeocode(any(), any())).thenReturn(true)
        whenever(salonService.applyBackfilledGeocode(any(), any())).thenReturn(true)

        val r = service().run(BackfillKind.ALL, limit = 100, dryRun = false)

        assertEquals(2, r.scanned)
        assertEquals(2, r.geocoded)
        verify(masterService).applyBackfilledGeocode(any(), any())
        verify(salonService).applyBackfilledGeocode(any(), any())
    }

    @Test
    fun `not configured short-circuits with a note and no scan`() {
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(5)
        val r = service(props(enabled = false)).run(BackfillKind.MASTER, 100, dryRun = true)

        assertEquals(0, r.scanned)
        assertEquals(5, r.remaining)
        assert(r.note != null)
        verify(geocoder, never()).geocode(any())
    }

    @Test
    fun `live write blocked when backfill disabled, but dryRun still previews`() {
        whenever(masterRepo.countCoordlessWithAddress()).thenReturn(3)
        val r = service(props(backfill = false)).run(BackfillKind.MASTER, 100, dryRun = false)

        assertEquals(0, r.scanned)
        assert(r.note != null)
        verify(geocoder, never()).geocode(any())
    }
}
