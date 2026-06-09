package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.entity.MasterProfile
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Real-Postgres contract for the catalog specialization filter — proves the
 * `jsonb_exists(specialization_tags, :key)` predicate (and the JSONB round-trip
 * through Hibernate's SqlTypes.JSON) actually behaves, which a mocked repository
 * cannot. Also exercises `requireTax = false` (offline-era visibility).
 */
class MasterCatalogSpecializationFilterIntegrationTest : AbstractIntegrationTest() {

    private fun newMaster(name: String, tags: List<String>?): MasterProfile {
        val user = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        return masterProfileRepository.save(
            MasterProfile(user = user, displayName = name, city = "Москва").apply {
                specializationTags = tags
            },
        )
    }

    @Test
    fun `specialization filter matches only masters carrying the tag`() {
        newMaster("Balayage Anna", listOf("balayage", "coloring"))
        newMaster("Manicure Olga", listOf("manicure"))
        newMaster("No tags Ivan", null)

        val balayage = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, specialization = "balayage",
        )
        assertEquals(listOf("Balayage Anna"), balayage.map { it.getDisplayName() })

        // No filter → all three active masters returned (require-tax off).
        val all = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, specialization = null,
        )
        assertEquals(3, all.size)

        // Unknown tag → empty.
        val none = masterProfileRepository.searchMasters(
            query = null, city = null, salonId = null, sort = "DEFAULT",
            requireTax = false, specialization = "nonexistent",
        )
        assertEquals(0, none.size)
    }

    @Test
    fun `specialization tags JSONB round-trips`() {
        val saved = newMaster("Roundtrip", listOf("keratin", "styling"))
        val reloaded = masterProfileRepository.findById(saved.id!!).orElseThrow()
        assertEquals(listOf("keratin", "styling"), reloaded.specializationTags)
    }
}
