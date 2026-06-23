package com.qleex.integration

import com.qleex.inventory.InventoryService
import com.qleex.inventory.dto.ReceiveStockDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.dto.UpsertSupplierDto
import com.qleex.inventory.enums.StockMovementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource

/**
 * #11 Фаза 1 — receiving from a supplier (V56) must tag the RECEIPT stock movement with the supplier
 * and surface it in the supplier's purchase history. Validates the migration + FK on real Postgres.
 */
@TestPropertySource(properties = ["app.inventory.enabled=true"])
class SupplierIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var inventoryService: InventoryService

    @Test
    fun `receiving from a supplier tags the movement and shows in purchase history`() {
        val setup = setupMasterWithSchedule()

        val supplier = inventoryService.createSupplier(
            setup.masterUser,
            UpsertSupplierDto(name = "ООО Краски", contact = "+7 999 123-45-67"),
        )
        val item = inventoryService.createItem(
            setup.masterUser,
            UpsertInventoryItemDto(name = "Лак", unit = "мл", unitCostKopecks = 15_000, stockMilliunits = 0),
        )

        inventoryService.receiveStock(
            setup.masterUser,
            item.id,
            ReceiveStockDto(quantityMilliunits = 5_000, unitCostKopecks = 20_000, supplierId = supplier.id),
        )

        val purchases = inventoryService.supplierPurchases(setup.masterUser, supplier.id)
        assertEquals(1, purchases.size)
        assertEquals(StockMovementType.RECEIPT, purchases.first().type)
        assertEquals(supplier.id, purchases.first().supplierId)
        assertEquals(5_000, purchases.first().quantityDeltaMilliunits)
        assertEquals(20_000, purchases.first().unitCostKopecks)
    }
}
