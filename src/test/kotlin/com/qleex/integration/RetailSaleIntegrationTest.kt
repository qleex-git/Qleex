package com.qleex.integration

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.inventory.InventoryService
import com.qleex.inventory.dto.SellRetailDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.enums.StockMovementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * #11 Фаза 1 — a retail sale (V60) must decrement stock (a SALE movement), persist the revenue, and
 * surface in the sales history. Validates the migration + SALE movement type on real Postgres.
 */
@TestPropertySource(properties = ["app.inventory.enabled=true"])
class RetailSaleIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var inventoryService: InventoryService

    @Autowired lateinit var incomeQueries: MasterIncomeQueries

    @Test
    fun `selling a product decrements stock, records the sale, and shows it in history`() {
        val setup = setupMasterWithSchedule()
        val u = setup.masterUser

        val item = inventoryService.createItem(
            u,
            UpsertInventoryItemDto(name = "Шампунь", unit = "шт", unitCostKopecks = 20_000, stockMilliunits = 10_000),
        )

        // Sell 3 units (3_000 milliunits) @ 800 ₽ (80_000 kopecks) → total = 80000 * 3000 / 1000 = 240_000.
        val sale = inventoryService.sellRetail(u, item.id, SellRetailDto(quantityMilliunits = 3_000, unitPriceKopecks = 80_000))
        assertEquals(240_000, sale.totalKopecks)

        val sales = inventoryService.listSales(u)
        assertEquals(1, sales.size)
        assertEquals(item.id, sales.first().itemId)
        assertEquals(240_000, sales.first().totalKopecks)

        // Newest movement is the SALE of −3_000, leaving balance 7_000 (10_000 opening − 3_000).
        val movements = inventoryService.listMovements(u, item.id)
        val saleMove = movements.first { it.type == StockMovementType.SALE }
        assertEquals(-3_000, saleMove.quantityDeltaMilliunits)
        assertEquals(7_000, saleMove.balanceAfterMilliunits)

        // The sale revenue feeds the master's separate retail-income line (by sold_at).
        val from = Instant.now().minus(1, ChronoUnit.DAYS)
        val to = Instant.now().plus(1, ChronoUnit.DAYS)
        assertEquals(240_000, incomeQueries.retailIncomeKopecks(setup.masterId, from, to))
    }
}
