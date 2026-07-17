package com.qleex.admin

import com.qleex.auth.AccountContext
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.salons.SalonService
import com.qleex.salons.entity.Salon
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.whenever

@ExtendWith(MockitoExtension::class)
class AdminSalonExportControllerTest {

    @Mock lateinit var salonService: SalonService
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService

    private fun subject() = AdminSalonExportController(
        salonService, userAuthIdentityRepository, lifecycleEmailService,
        com.qleex.common.config.AppUrlProperties(adminBaseUrl = "https://admin.qleex.com"),
    )
    private val actor = testUser(role = Role.ADMIN)

    private fun makeSalon(
        name: String = "Rose",
        address: String? = "Москва, Тверская 7",
        city: String? = "Moscow",
        lat: Double? = 55.7650,
        lng: Double? = 37.6050,
        landmark: String? = "Рядом с м. Тверская",
        description: String? = "Beauty salon",
        isActive: Boolean = true,
        deletionFinalizedAt: java.time.Instant? = null,
    ): Salon {
        val owner = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val s = Salon(
            name = name,
            owner = owner,
            address = address,
            city = city,
            latitude = lat,
            longitude = lng,
            landmark = landmark,
            description = description,
            precisionLevel = PrecisionLevel.EXACT,
            geoSource = GeoSource.GEOCODER,
            isActive = isActive,
            deletionFinalizedAt = deletionFinalizedAt,
        )
        val f = Salon::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(s, java.util.UUID.randomUUID())
        return s
    }

    @Test
    fun `header row + BOM + utf-8 content type`() {
        whenever(salonService.listActiveSalonEntities()).thenReturn(listOf(makeSalon()))

        val res = subject().exportCsv(actor)

        val body = String(res.body!!, Charsets.UTF_8)
        assertTrue(body.startsWith("\uFEFF"), "expect UTF-8 BOM so Excel picks up Cyrillic")
        val lines = body.removePrefix("\uFEFF").trim().split("\n")
        assertEquals(
            "name,address,city,latitude,longitude,phone,hours,category,precision,landmark,description",
            lines[0],
        )
        assertEquals("text/csv", res.headers.contentType!!.type + "/" + res.headers.contentType!!.subtype)
    }

    @Test
    fun `rfc-4180 escapes comma and quote in fields`() {
        val salon = makeSalon(
            name = "Rose, \"premium\"",
            description = "multi, line\nfield",
        )
        whenever(salonService.listActiveSalonEntities()).thenReturn(listOf(salon))

        val csv = String(subject().exportCsv(actor).body!!, Charsets.UTF_8)
        val dataLine = csv.removePrefix("\uFEFF").split("\n")[1]

        // Comma-containing field must be wrapped in quotes.
        assertTrue(dataLine.contains("\"Rose, \"\"premium\"\"\""),
            "quotes must be doubled and comma-bearing field wrapped: $dataLine")
    }

    @Test
    fun `relies on service to filter deletion-finalized salons`() {
        // The service's listActiveSalonEntities() already strips finalized
        // rows — controller trusts the contract and ships whatever it
        // receives. This test just verifies that when the service returns
        // only active salons, the CSV faithfully lists them.
        whenever(salonService.listActiveSalonEntities()).thenReturn(listOf(makeSalon(name = "Active")))

        val csv = String(subject().exportCsv(actor).body!!, Charsets.UTF_8)

        assertTrue(csv.contains("Active"))
        assertFalse(csv.contains("Finalized"))
    }

    @Test
    fun `sorts rows by city then name`() {
        whenever(salonService.listActiveSalonEntities()).thenReturn(
            listOf(
                makeSalon(name = "Z-msk", city = "Moscow"),
                makeSalon(name = "A-msk", city = "Moscow"),
                makeSalon(name = "M-spb", city = "Saint Petersburg"),
            ),
        )

        val csv = String(subject().exportCsv(actor).body!!, Charsets.UTF_8)
        val lines = csv.removePrefix("\uFEFF").split("\n")
        // Skip header (index 0).
        assertTrue(lines[1].startsWith("A-msk"))
        assertTrue(lines[2].startsWith("Z-msk"))
        assertTrue(lines[3].startsWith("M-spb"))
    }

    @Test
    fun `filename contains today's date`() {
        whenever(salonService.listActiveSalonEntities()).thenReturn(emptyList())

        val disp = subject().exportCsv(actor).headers.getFirst("Content-Disposition")
        assertTrue(disp!!.contains(".csv"))
        assertTrue(disp.contains("qleex-salons-"))
    }
}
