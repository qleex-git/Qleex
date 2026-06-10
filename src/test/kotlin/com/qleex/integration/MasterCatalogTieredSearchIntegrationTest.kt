package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ServiceCategory
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Real-Postgres contract for the avito-style tiered search mode
 * (`tiered = true`, активируется только при q+category одновременно — чипы
 * «Популярные услуги» на главной).
 *
 * Tier 1 — service-name match in the selected city,
 * Tier 2 — same-city masters of the category (no name match),
 * Tier 3 — other-city masters of the category / name match.
 * Masters outside both the name and category match never appear; in
 * non-tiered mode the original strict-AND semantics stay intact.
 */
class MasterCatalogTieredSearchIntegrationTest : AbstractIntegrationTest() {

    private fun newMaster(name: String, city: String, serviceName: String, category: ServiceCategory?): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        val profile = masterProfileRepository.save(
            MasterProfile(user = user, displayName = name, city = city),
        )
        masterServiceRepository.save(
            MasterService(master = profile, name = serviceName, priceKopecks = 100_000, durationMinutes = 60, category = category),
        )
        return profile
    }

    private fun search(tiered: Boolean) = masterProfileRepository.searchMasters(
        query = "Окрашивание",
        city = "Москва",
        salonId = null,
        sort = "DEFAULT",
        category = ServiceCategory.COLORING.name,
        requireTax = false,
        tiered = tiered,
    )

    @Test
    fun `tiered mode ranks name match, then same-city category, then other cities`() {
        newMaster("Tier1 Анна", "Москва", "Окрашивание волос", ServiceCategory.COLORING)
        newMaster("Tier2 Ольга", "Москва", "Балаяж", ServiceCategory.COLORING)
        newMaster("Tier3 Ирина", "Казань", "Балаяж люкс", ServiceCategory.COLORING)
        newMaster("Мимо Иван", "Москва", "Маникюр", ServiceCategory.MANICURE)

        val result = search(tiered = true)

        assertEquals(
            listOf("Tier1 Анна", "Tier2 Ольга", "Tier3 Ирина"),
            result.map { it.getDisplayName() },
        )
        assertEquals(listOf(1, 2, 3), result.map { it.getMatchTier() })
    }

    @Test
    fun `tier 1 includes uncategorized service matched by name`() {
        // Master named the service right but never set a category — the whole
        // point of OR-combining q with category in tiered mode.
        newMaster("Безкатегории Мария", "Москва", "Окрашивание бровей", null)

        val result = search(tiered = true)

        assertEquals(listOf("Безкатегории Мария"), result.map { it.getDisplayName() })
        assertEquals(listOf(1), result.map { it.getMatchTier() })
    }

    @Test
    fun `non-tiered mode keeps strict AND semantics and zero matchTier`() {
        newMaster("Tier1 Анна", "Москва", "Окрашивание волос", ServiceCategory.COLORING)
        newMaster("Другой город", "Казань", "Окрашивание", ServiceCategory.COLORING)
        newMaster("Безкатегории Мария", "Москва", "Окрашивание бровей", null)

        val result = search(tiered = false)

        // Strict: city pinned + name AND category both required.
        assertEquals(listOf("Tier1 Анна"), result.map { it.getDisplayName() })
        assertEquals(listOf(0), result.map { it.getMatchTier() })
    }
}
