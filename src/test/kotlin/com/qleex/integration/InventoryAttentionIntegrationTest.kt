package com.qleex.integration

import com.qleex.inventory.InventoryService
import com.qleex.inventory.dto.UpsertInventoryItemDto
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * #11 Фаза 1 — the "needs attention" list (V58) must surface items that are low-stock OR at/below their
 * reorder point OR expiring within the window, and exclude healthy items. Validates the migration +
 * the OR-predicate JPQL on real Postgres.
 */
@TestPropertySource(properties = ["app.inventory.enabled=true"])
class InventoryAttentionIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var inventoryService: InventoryService

    @Test
    fun `attention surfaces low-stock, below-reorder and expiring items but not healthy ones`() {
        val setup = setupMasterWithSchedule()
        val u = setup.masterUser
        val soon = Instant.now().plus(10, ChronoUnit.DAYS)
        val later = Instant.now().plus(100, ChronoUnit.DAYS)

        inventoryService.createItem(u, UpsertInventoryItemDto(name = "Lowstock", unit = "мл", unitCostKopecks = 10_000, stockMilliunits = 200, lowStockThresholdMilliunits = 1_000))
        inventoryService.createItem(u, UpsertInventoryItemDto(name = "Expiring", unit = "мл", unitCostKopecks = 10_000, stockMilliunits = 5_000, expiresAt = soon))
        inventoryService.createItem(u, UpsertInventoryItemDto(name = "Reorder", unit = "мл", unitCostKopecks = 10_000, stockMilliunits = 500, reorderPointMilliunits = 800))
        inventoryService.createItem(u, UpsertInventoryItemDto(name = "Fine", unit = "мл", unitCostKopecks = 10_000, stockMilliunits = 5_000, expiresAt = later))

        val names = inventoryService.attentionItems(u, 30).map { it.name }.toSet()

        assertTrue(names.containsAll(setOf("Lowstock", "Expiring", "Reorder")), "all three attention reasons surface; got $names")
        assertFalse(names.contains("Fine"), "a healthy item (stock ok, expires far out) must not appear")
    }
}
