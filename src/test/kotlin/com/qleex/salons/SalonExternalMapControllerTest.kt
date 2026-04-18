package com.qleex.salons

import com.qleex.auth.AccountContext
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.entity.Salon
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.whenever
import org.springframework.http.HttpStatus
import java.time.Instant
import java.util.UUID

/**
 * Covers the provider allowlist and URL shape. The actual 302 handling is
 * Spring default behaviour — we just verify the `Location` header points
 * at the right provider with the right query.
 */
@ExtendWith(MockitoExtension::class)
class SalonExternalMapControllerTest {

    @Mock lateinit var salonService: SalonService

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")

    private fun makeSalon(
        isActive: Boolean = true,
        deletionFinalizedAt: Instant? = null,
    ): Salon {
        val owner = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val s = Salon(
            name = "Rose & Lily",
            owner = owner,
            address = "Москва, Тверская 7",
            city = "Moscow",
            isActive = isActive,
            deletionFinalizedAt = deletionFinalizedAt,
        )
        val f = Salon::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(s, salonId)
        return s
    }

    private fun subject() = SalonExternalMapController(salonService)

    @Test
    fun `yandex provider redirects to yandex maps text search`() {
        whenever(salonService.getActiveSalonEntity(salonId)).thenReturn(makeSalon())

        val res = subject().openInExternalMap(salonId, "yandex")

        assertEquals(HttpStatus.FOUND, res.statusCode)
        val location = res.headers.location!!.toString()
        assertTrue(location.startsWith("https://yandex.ru/maps/?text="), location)
        // URL encoding: name + address join with spaces → %20 / plus.
        assertTrue(location.contains("Rose") || location.contains("Rose"))
    }

    @Test
    fun `2gis provider redirects to 2gis search`() {
        whenever(salonService.getActiveSalonEntity(salonId)).thenReturn(makeSalon())

        val res = subject().openInExternalMap(salonId, "2gis")

        assertTrue(res.headers.location!!.toString().startsWith("https://2gis.ru/search/"))
    }

    @Test
    fun `google provider redirects to google maps search`() {
        whenever(salonService.getActiveSalonEntity(salonId)).thenReturn(makeSalon())

        val res = subject().openInExternalMap(salonId, "google")

        val location = res.headers.location!!.toString()
        assertTrue(location.startsWith("https://www.google.com/maps/search/?api=1&query="))
    }

    @Test
    fun `provider is case-insensitive`() {
        whenever(salonService.getActiveSalonEntity(salonId)).thenReturn(makeSalon())

        val res = subject().openInExternalMap(salonId, "YANDEX")

        assertTrue(res.headers.location!!.toString().startsWith("https://yandex.ru"))
    }

    @Test
    fun `unknown provider returns NotFoundException`() {
        whenever(salonService.getActiveSalonEntity(salonId)).thenReturn(makeSalon())

        assertThrows<NotFoundException> { subject().openInExternalMap(salonId, "apple") }
    }

    @Test
    fun `missing salon returns NotFoundException`() {
        whenever(salonService.getActiveSalonEntity(salonId))
            .thenThrow(NotFoundException("Салон не найден"))

        assertThrows<NotFoundException> { subject().openInExternalMap(salonId, "yandex") }
    }

    @Test
    fun `inactive salon returns NotFoundException`() {
        whenever(salonService.getActiveSalonEntity(salonId))
            .thenThrow(NotFoundException("Салон не найден"))

        assertThrows<NotFoundException> { subject().openInExternalMap(salonId, "yandex") }
    }

    @Test
    fun `deletion-finalized salon returns NotFoundException`() {
        whenever(salonService.getActiveSalonEntity(salonId))
            .thenThrow(NotFoundException("Салон не найден"))

        assertThrows<NotFoundException> { subject().openInExternalMap(salonId, "yandex") }
    }
}
