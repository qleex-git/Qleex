package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.entity.User
import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.Role
import com.qleex.users.enums.SavedAddressLabel
import com.qleex.users.repository.UserSavedAddressRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException

/**
 * Integration contract for `user_saved_addresses`:
 *
 *  * HOME/WORK unique-per-user (partial indexes V16:30-36)
 *  * OTHER can repeat (used for "Дача", "Офис#2", ...)
 *  * FK cascades on user delete
 *  * CHECK (latitude IS NOT NULL) = (longitude IS NOT NULL) — paired coords
 *  * accessNotes JSONB round-trips through Hibernate's SqlTypes.JSON
 */
class UserSavedAddressRepositoryIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var savedAddressRepository: UserSavedAddressRepository

    private fun newClient() = userRepository.save(
        User(role = Role.CLIENT, accountContext = AccountContext.CLIENT),
    )

    private fun savedAddress(
        owner: User,
        label: SavedAddressLabel = SavedAddressLabel.OTHER,
        address: String = "Москва, Тверская 7",
        latitude: Double = 55.765,
        longitude: Double = 37.605,
        accessNotes: Map<String, Any?>? = null,
    ) = UserSavedAddress(
        user = owner,
        label = label,
        title = label.name,
        address = address,
        shortAddress = null,
        latitude = latitude,
        longitude = longitude,
        precisionLevel = PrecisionLevel.EXACT,
        geoSource = GeoSource.GEOCODER,
        accessNotes = accessNotes,
    )

    @Test
    fun `saves and retrieves by user ordered by createdAt desc`() {
        val owner = newClient()
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.HOME))
        Thread.sleep(10)
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.WORK, address = "Работа"))

        val all = savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(owner.id!!)

        assertEquals(2, all.size)
        // Most recent first.
        assertEquals(SavedAddressLabel.WORK, all[0].label)
        assertEquals(SavedAddressLabel.HOME, all[1].label)
    }

    @Test
    fun `HOME uniqueness enforced at DB level`() {
        val owner = newClient()
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.HOME))

        assertThrows<DataIntegrityViolationException> {
            savedAddressRepository.saveAndFlush(savedAddress(owner, label = SavedAddressLabel.HOME, address = "другой"))
        }
    }

    @Test
    fun `WORK uniqueness enforced at DB level`() {
        val owner = newClient()
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.WORK))

        assertThrows<DataIntegrityViolationException> {
            savedAddressRepository.saveAndFlush(savedAddress(owner, label = SavedAddressLabel.WORK, address = "другой"))
        }
    }

    @Test
    fun `OTHER can repeat for one user`() {
        val owner = newClient()
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.OTHER, address = "Дача"))
        savedAddressRepository.saveAndFlush(
            savedAddress(owner, label = SavedAddressLabel.OTHER, address = "Офис #2"),
        )

        val all = savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(owner.id!!)
        assertEquals(2, all.size)
        assertTrue(all.all { it.label == SavedAddressLabel.OTHER })
    }

    @Test
    fun `two users can each have their own HOME`() {
        val a = newClient()
        val b = newClient()
        savedAddressRepository.save(savedAddress(a, label = SavedAddressLabel.HOME))
        savedAddressRepository.saveAndFlush(savedAddress(b, label = SavedAddressLabel.HOME, address = "Другой дом"))

        assertEquals(1, savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(a.id!!).size)
        assertEquals(1, savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(b.id!!).size)
    }

    @Test
    fun `findByIdAndUserId returns nothing for other users' rows`() {
        val a = newClient()
        val b = newClient()
        val row = savedAddressRepository.save(savedAddress(a, label = SavedAddressLabel.HOME))

        val crossRead = savedAddressRepository.findByIdAndUserId(row.id!!, b.id!!)
        assertNull(crossRead, "A user must not be able to read another user's saved address")
    }

    @Test
    fun `accessNotes JSONB round-trips with mixed value types`() {
        val owner = newClient()
        val notes = mapOf(
            "entrance" to "3",
            "floor" to 5,          // numeric — must survive JSONB round-trip
            "comment" to "во дворе, за шлагбаумом",
        )
        val saved = savedAddressRepository.saveAndFlush(savedAddress(owner, accessNotes = notes))

        val reloaded = savedAddressRepository.findByIdAndUserId(saved.id!!, owner.id!!)
        assertEquals("3", reloaded!!.accessNotes?.get("entrance"))
        assertEquals("во дворе, за шлагбаумом", reloaded.accessNotes?.get("comment"))
        // JSONB stores numbers as Integer; Jackson may deserialize as Int or Long.
        val floor = reloaded.accessNotes?.get("floor")
        assertTrue(floor is Number && (floor as Number).toInt() == 5)
    }

    @Test
    fun `FK cascade deletes addresses when user is deleted`() {
        val owner = newClient()
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.HOME))
        savedAddressRepository.save(savedAddress(owner, label = SavedAddressLabel.WORK, address = "Работа"))
        assertEquals(2, savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(owner.id!!).size)

        // Raw SQL delete of user row should cascade.
        dataSource.connection.use { conn ->
            conn.prepareStatement("DELETE FROM users WHERE id = ?").use { ps ->
                ps.setObject(1, owner.id)
                ps.executeUpdate()
            }
        }

        assertEquals(0, savedAddressRepository.findAllByUserIdOrderByCreatedAtDesc(owner.id!!).size)
    }
}
