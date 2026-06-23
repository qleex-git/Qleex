package com.qleex.inventory

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.repository.BookingRepository
import com.qleex.inventory.entity.InventoryItem
import com.qleex.inventory.entity.MaterialConsumption
import com.qleex.inventory.entity.ServiceMaterial
import com.qleex.inventory.repository.InventoryItemRepository
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.inventory.repository.StockMovementRepository
import com.qleex.inventory.repository.ServiceMaterialRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class InventoryDeductionServiceTest {

    private val bookingRepository: BookingRepository = mock()
    private val serviceMaterialRepository: ServiceMaterialRepository = mock()
    private val itemRepository: InventoryItemRepository = mock()
    private val consumptionRepository: MaterialConsumptionRepository = mock()
    private val movementRepository: StockMovementRepository = mock()
    private val lowStockNotifier: LowStockNotifier = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-06-22T10:00:00Z"), ZoneOffset.UTC)

    private fun service(enabled: Boolean = true) = InventoryDeductionService(
        bookingRepository, serviceMaterialRepository, itemRepository, consumptionRepository,
        movementRepository, lowStockNotifier, InventoryProperties(enabled), meterRegistry, clock,
    )

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-0000000000b3")

    private val masterProfile: MasterProfile = mock { on { id } doReturn masterId }
    private val masterService: MasterService = mock { on { id } doReturn serviceId }

    private fun item(stock: Long = 5_000, unitCost: Long = 15_000, active: Boolean = true): InventoryItem =
        InventoryItem(master = masterProfile, name = "Лак", unit = "мл", unitCostKopecks = unitCost, stockMilliunits = stock, isActive = active)

    private fun booking(serviceCount: Int = 1): Booking {
        val items = (1..serviceCount).map { mock<BookingServiceItem> { on { service } doReturn masterService } }
        return mock {
            on { master } doReturn masterProfile
            on { serviceItems } doReturn items.toMutableList()
        }
    }

    private fun stubReady(b: Booking, vararg bom: ServiceMaterial) {
        whenever(consumptionRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(b))
        whenever(serviceMaterialRepository.findAllByServiceIdWithItem(serviceId)).thenReturn(bom.toList())
    }

    @Test
    fun `deducts BOM stock and records the COGS snapshot`() {
        val it = item(stock = 5_000, unitCost = 15_000) // 150 ₽/unit, 5 units in stock
        val b = booking(1)
        stubReady(b, ServiceMaterial(service = masterService, inventoryItem = it, quantityMilliunits = 500)) // 0.5 unit/service
        val captor = argumentCaptor<MaterialConsumption>()

        service().deductForBooking(bookingId)

        assertEquals(4_500, it.stockMilliunits) // 5000 − 500
        verify(consumptionRepository).save(captor.capture())
        assertEquals(7_500, captor.firstValue.materialCostKopecks) // 15000 × 500 / 1000 = 7500 (75 ₽)
        assertEquals(serviceId, captor.firstValue.serviceId)
        assertEquals(masterId, captor.firstValue.masterId)
    }

    @Test
    fun `idempotent — skips a booking already deducted`() {
        whenever(consumptionRepository.existsByBookingId(bookingId)).thenReturn(true)

        service().deductForBooking(bookingId)

        verify(bookingRepository, never()).findById(any())
        verify(consumptionRepository, never()).save(any())
    }

    @Test
    fun `flag off — no-op (does not even check idempotency)`() {
        service(enabled = false).deductForBooking(bookingId)
        verify(consumptionRepository, never()).existsByBookingId(any())
    }

    @Test
    fun `clamps stock at zero on over-consumption but bills the full cost`() {
        val it = item(stock = 300, unitCost = 10_000) // only 0.3 unit on hand
        val b = booking(1)
        stubReady(b, ServiceMaterial(service = masterService, inventoryItem = it, quantityMilliunits = 500)) // needs 0.5
        val captor = argumentCaptor<MaterialConsumption>()

        service().deductForBooking(bookingId)

        assertEquals(0, it.stockMilliunits) // clamped, never negative
        verify(consumptionRepository).save(captor.capture())
        assertEquals(5_000, captor.firstValue.materialCostKopecks) // full 0.5 unit: 10000 × 500 / 1000
    }

    @Test
    fun `combo (same service rendered twice) deducts double`() {
        val it = item(stock = 5_000)
        val b = booking(serviceCount = 2)
        stubReady(b, ServiceMaterial(service = masterService, inventoryItem = it, quantityMilliunits = 500))

        service().deductForBooking(bookingId)

        assertEquals(4_000, it.stockMilliunits) // 5000 − 500 × 2
    }

    @Test
    fun `inactive material neither deducts nor costs`() {
        val it = item(stock = 5_000, active = false)
        val b = booking(1)
        stubReady(b, ServiceMaterial(service = masterService, inventoryItem = it, quantityMilliunits = 500))
        val captor = argumentCaptor<MaterialConsumption>()

        service().deductForBooking(bookingId)

        assertEquals(5_000, it.stockMilliunits) // untouched
        verify(consumptionRepository).save(captor.capture())
        assertEquals(0, captor.firstValue.materialCostKopecks)
    }

    @Test
    fun `service with no BOM records no consumption`() {
        val b = booking(1)
        stubReady(b) // empty BOM

        service().deductForBooking(bookingId)

        verify(consumptionRepository, never()).save(any())
    }
}
