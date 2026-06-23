package com.qleex.inventory

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.inventory.dto.AdjustStockDto
import com.qleex.inventory.dto.ReceiveStockDto
import com.qleex.inventory.dto.SellRetailDto
import com.qleex.inventory.entity.RetailSale
import com.qleex.inventory.dto.ServiceMaterialLine
import com.qleex.inventory.dto.SetServiceMaterialsDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.dto.UpsertSupplierDto
import com.qleex.inventory.entity.InventoryItem
import com.qleex.inventory.entity.ServiceMaterial
import com.qleex.inventory.entity.Supplier
import com.qleex.inventory.enums.StockMovementType
import com.qleex.inventory.repository.InventoryItemRepository
import com.qleex.inventory.repository.RetailSaleRepository
import com.qleex.inventory.repository.ServiceMaterialRepository
import com.qleex.inventory.repository.StockMovementRepository
import com.qleex.inventory.repository.SupplierRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Optional
import java.util.UUID

class InventoryServiceTest {

    private val itemRepository: InventoryItemRepository = mock()
    private val materialRepository: ServiceMaterialRepository = mock()
    private val masterProfileRepository: MasterProfileRepository = mock()
    private val masterServiceRepository: MasterServiceRepository = mock()
    private val movementRepository: StockMovementRepository = mock()
    private val supplierRepository: SupplierRepository = mock()
    private val retailSaleRepository: RetailSaleRepository = mock()
    private val lowStockNotifier: LowStockNotifier = mock()
    private val properties = InventoryProperties(enabled = true)
    private val service = InventoryService(itemRepository, materialRepository, masterProfileRepository, masterServiceRepository, movementRepository, supplierRepository, retailSaleRepository, lowStockNotifier, properties)

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-0000000000a3")
    private val itemId = UUID.fromString("00000000-0000-0000-0000-0000000000a4")

    private val user: User = mock { on { id } doReturn userId }
    private val masterProfile: MasterProfile = mock { on { id } doReturn masterId }

    @BeforeEach
    fun setUp() {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun item(id: UUID = itemId, stock: Long = 5_000, threshold: Long? = null, active: Boolean = true): InventoryItem {
        val it = InventoryItem(
            master = masterProfile, name = "Лак", unit = "мл",
            unitCostKopecks = 15_000, stockMilliunits = stock, lowStockThresholdMilliunits = threshold, isActive = active,
        )
        setId(it, id)
        return it
    }

    @Test
    fun `createItem persists and returns the dto`() {
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { inv ->
            (inv.arguments[0] as InventoryItem).also { setId(it, itemId) }
        }

        val dto = service.createItem(user, UpsertInventoryItemDto(name = "  Лак  ", unit = "мл", unitCostKopecks = 15_000, stockMilliunits = 5_000))

        assertEquals("Лак", dto.name) // trimmed
        assertEquals(15_000, dto.unitCostKopecks)
        assertEquals(5_000, dto.stockMilliunits)
        assertFalse(dto.lowStock)
    }

    @Test
    fun `lowStock is true when stock is at or below the threshold`() {
        whenever(itemRepository.findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId)).thenReturn(listOf(item(stock = 500, threshold = 1_000)))
        assertTrue(service.listItems(user).single().lowStock)
    }

    @Test
    fun `updateItem mutates the owned item`() {
        val existing = item()
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }

        val dto = service.updateItem(user, itemId, UpsertInventoryItemDto(name = "Гель", unit = "г", unitCostKopecks = 20_000, stockMilliunits = 3_000))

        assertEquals("Гель", dto.name)
        assertEquals("г", dto.unit)
        assertEquals(20_000, existing.unitCostKopecks)
    }

    @Test
    fun `deleteItem soft-deletes (isActive=false)`() {
        val existing = item()
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }

        service.deleteItem(user, itemId)

        assertFalse(existing.isActive)
        verify(itemRepository).save(existing)
    }

    @Test
    fun `update on a non-owned item returns 404`() {
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(null)
        assertThrows(NotFoundException::class.java) {
            service.updateItem(user, itemId, UpsertInventoryItemDto(name = "X", unit = "мл", unitCostKopecks = 0, stockMilliunits = 0))
        }
    }

    @Test
    fun `disabled flag yields 404 on every method`() {
        val disabled = InventoryService(itemRepository, materialRepository, masterProfileRepository, masterServiceRepository, movementRepository, supplierRepository, retailSaleRepository, lowStockNotifier, InventoryProperties(enabled = false))
        assertThrows(NotFoundException::class.java) { disabled.listItems(user) }
    }

    @Test
    fun `setServiceMaterials replaces the BOM and dedupes duplicate lines`() {
        val masterService: MasterService = mock { on { id } doReturn serviceId; on { master } doReturn masterProfile }
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)
        val theItem = item()
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(theItem)
        whenever(materialRepository.findAllByServiceIdWithItem(serviceId))
            .thenReturn(listOf(ServiceMaterial(service = masterService, inventoryItem = theItem, quantityMilliunits = 250)))

        // Two lines for the SAME item — must collapse to one save (last quantity wins).
        service.setServiceMaterials(
            user, serviceId,
            SetServiceMaterialsDto(listOf(ServiceMaterialLine(itemId, 100), ServiceMaterialLine(itemId, 250))),
        )

        verify(materialRepository).deleteAllByServiceId(serviceId)
        verify(materialRepository, times(1)).save(any<ServiceMaterial>())
    }

    @Test
    fun `setServiceMaterials on a non-owned service returns 404`() {
        val otherProfile: MasterProfile = mock { on { id } doReturn UUID.randomUUID() }
        val masterService: MasterService = mock { on { id } doReturn serviceId; on { master } doReturn otherProfile }
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(masterService))

        assertThrows(NotFoundException::class.java) {
            service.setServiceMaterials(user, serviceId, SetServiceMaterialsDto(emptyList()))
        }
    }

    @Test
    fun `setServiceMaterials rejects a material that is not the master's`() {
        val masterService: MasterService = mock { on { id } doReturn serviceId; on { master } doReturn masterProfile }
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterService)
        whenever(itemRepository.findByIdAndMasterId(eq(itemId), eq(masterId))).thenReturn(null)

        assertThrows(BusinessRuleException::class.java) {
            service.setServiceMaterials(user, serviceId, SetServiceMaterialsDto(listOf(ServiceMaterialLine(itemId, 100))))
        }
    }

    @Test
    fun `receiveStock adds stock, blends weighted-average cost, records a RECEIPT movement`() {
        val existing = item(stock = 5_000) // cost 15_000
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }

        // Receive 5_000 @ 25_000 → stock 10_000, cost = (5000*15000 + 5000*25000)/10000 = 20_000.
        val dto = service.receiveStock(user, itemId, ReceiveStockDto(quantityMilliunits = 5_000, unitCostKopecks = 25_000))

        assertEquals(10_000, dto.stockMilliunits)
        assertEquals(20_000, dto.unitCostKopecks)
        verify(movementRepository).save(
            argThat {
                type == StockMovementType.RECEIPT && quantityDeltaMilliunits == 5_000L && balanceAfterMilliunits == 10_000L
            },
        )
    }

    @Test
    fun `receiveStock keeps the current cost when no unit cost is given`() {
        val existing = item(stock = 5_000)
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }

        val dto = service.receiveStock(user, itemId, ReceiveStockDto(quantityMilliunits = 2_000))

        assertEquals(7_000, dto.stockMilliunits)
        assertEquals(15_000, dto.unitCostKopecks) // unchanged
    }

    @Test
    fun `adjustStock sets stock to the new value and records the signed delta`() {
        val existing = item(stock = 5_000)
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }

        val dto = service.adjustStock(user, itemId, AdjustStockDto(newStockMilliunits = 3_000))

        assertEquals(3_000, dto.stockMilliunits)
        verify(movementRepository).save(
            argThat {
                type == StockMovementType.ADJUSTMENT && quantityDeltaMilliunits == -2_000L && balanceAfterMilliunits == 3_000L
            },
        )
    }

    @Test
    fun `lowStockItems returns the master's low-stock items`() {
        whenever(itemRepository.findLowStock(masterId)).thenReturn(listOf(item(stock = 200, threshold = 1_000)))
        val result = service.lowStockItems(user)
        assertEquals(1, result.size)
        assertTrue(result.single().lowStock)
    }

    @Test
    fun `needsReorder is true when stock is at or below the reorder point`() {
        val it = item(stock = 800).apply { reorderPointMilliunits = 1_000 }
        whenever(itemRepository.findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId)).thenReturn(listOf(it))
        assertTrue(service.listItems(user).single().needsReorder)
    }

    @Test
    fun `attentionItems returns items needing attention`() {
        whenever(itemRepository.findNeedingAttention(eq(masterId), any())).thenReturn(listOf(item(stock = 200, threshold = 1_000)))
        val result = service.attentionItems(user, 30)
        assertEquals(1, result.size)
        assertTrue(result.single().lowStock)
    }

    private val supplierId = UUID.fromString("00000000-0000-0000-0000-0000000000a5")

    private fun supplier(id: UUID = supplierId): Supplier =
        Supplier(master = masterProfile, name = "ООО Краски").also { setId(it, id) }

    @Test
    fun `createSupplier persists and returns the dto (trimmed)`() {
        whenever(supplierRepository.save(any<Supplier>())).thenAnswer { (it.arguments[0] as Supplier).also { s -> setId(s, supplierId) } }

        val dto = service.createSupplier(user, UpsertSupplierDto(name = "  ООО Краски  ", contact = " +7 999 ", note = null))

        assertEquals("ООО Краски", dto.name)
        assertEquals("+7 999", dto.contact)
    }

    @Test
    fun `receiveStock with a supplier ownership-checks it and tags the movement`() {
        val existing = item(stock = 5_000)
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }
        whenever(supplierRepository.findByIdAndMasterId(supplierId, masterId)).thenReturn(supplier())

        service.receiveStock(user, itemId, ReceiveStockDto(quantityMilliunits = 2_000, supplierId = supplierId))

        verify(movementRepository).save(argThat { type == StockMovementType.RECEIPT && this.supplierId == supplierId })
    }

    @Test
    fun `receiveStock rejects a supplier that is not the master's`() {
        val existing = item(stock = 5_000)
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(supplierRepository.findByIdAndMasterId(supplierId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.receiveStock(user, itemId, ReceiveStockDto(quantityMilliunits = 2_000, supplierId = supplierId))
        }
    }

    @Test
    fun `sellRetail decrements stock, computes the total, records a SALE movement and a sale row`() {
        val existing = item(stock = 5_000)
        whenever(itemRepository.findByIdAndMasterId(itemId, masterId)).thenReturn(existing)
        whenever(itemRepository.save(any<InventoryItem>())).thenAnswer { it.arguments[0] }
        whenever(retailSaleRepository.save(any<RetailSale>()))
            .thenAnswer { (it.arguments[0] as RetailSale).also { s -> setId(s, UUID.randomUUID()) } }

        // Sell 2 units (2_000 milliunits) @ 50_000 kopecks/unit → total = 50000 * 2000 / 1000 = 100_000.
        val dto = service.sellRetail(user, itemId, SellRetailDto(quantityMilliunits = 2_000, unitPriceKopecks = 50_000))

        assertEquals(100_000, dto.totalKopecks)
        assertEquals(2_000, dto.quantityMilliunits)
        assertEquals(3_000, existing.stockMilliunits) // 5_000 − 2_000
        verify(movementRepository).save(
            argThat {
                type == StockMovementType.SALE && quantityDeltaMilliunits == -2_000L && balanceAfterMilliunits == 3_000L
            },
        )
    }
}
