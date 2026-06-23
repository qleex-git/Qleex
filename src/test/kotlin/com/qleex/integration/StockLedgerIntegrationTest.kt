package com.qleex.integration

import com.qleex.inventory.InventoryService
import com.qleex.inventory.dto.AdjustStockDto
import com.qleex.inventory.dto.ReceiveStockDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.enums.StockMovementType
import com.qleex.inventory.repository.InventoryItemRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource

/**
 * #11 Фаза 1 — the stock-movement ledger (V52) must reconcile: the item's on-hand balance equals the
 * latest movement's balance_after and the sum of all movement deltas (opening + receipts + adjustments
 * + consumption). Validates the migration + entity + weighted-average cost on real Postgres.
 */
@TestPropertySource(properties = ["app.inventory.enabled=true"])
class StockLedgerIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var inventoryService: InventoryService

    @Autowired lateinit var itemRepository: InventoryItemRepository

    @Test
    fun `receive and adjust build a ledger that reconciles to the item balance`() {
        val setup = setupMasterWithSchedule()

        // Opening stock 5_000 @ 15_000 (createItem records an opening ADJUSTMENT).
        val created = inventoryService.createItem(
            setup.masterUser,
            UpsertInventoryItemDto(name = "Лак", unit = "мл", unitCostKopecks = 15_000, stockMilliunits = 5_000),
        )

        // Receive 5_000 @ 25_000 → stock 10_000, weighted-avg cost = (5000*15000 + 5000*25000)/10000 = 20_000.
        inventoryService.receiveStock(setup.masterUser, created.id, ReceiveStockDto(quantityMilliunits = 5_000, unitCostKopecks = 25_000))
        // Adjust (инвентаризация) down to 8_000 → delta −2_000.
        inventoryService.adjustStock(setup.masterUser, created.id, AdjustStockDto(newStockMilliunits = 8_000))

        val item = itemRepository.findById(created.id).orElseThrow()
        assertEquals(8_000, item.stockMilliunits)
        assertEquals(20_000, item.unitCostKopecks)

        val movements = inventoryService.listMovements(setup.masterUser, created.id)
        assertEquals(3, movements.size, "opening + receipt + adjustment")
        // Newest first.
        assertEquals(StockMovementType.ADJUSTMENT, movements.first().type)
        assertEquals(8_000, movements.first().balanceAfterMilliunits)

        // Reconcile: balance == latest balance_after == Σ deltas (5000 opening + 5000 receipt − 2000 adjust).
        assertEquals(item.stockMilliunits, movements.first().balanceAfterMilliunits)
        assertEquals(item.stockMilliunits, movements.sumOf { it.quantityDeltaMilliunits })
    }
}
