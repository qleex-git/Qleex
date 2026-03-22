package com.qleex.masters

import com.qleex.common.config.AppUrlProperties
import com.qleex.masters.entity.MasterProfile
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class QrCodeServiceTest {

    private val urlProperties = AppUrlProperties(clientBaseUrl = "https://qleex.com")
    private val deepLinkBuilder = DeepLinkBuilder(urlProperties)
    private val service = QrCodeService(deepLinkBuilder)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testProfile(slug: String? = null): MasterProfile {
        val user = testUser(id = UUID.randomUUID(), role = Role.MASTER)
        val profile = MasterProfile(user = user, displayName = "Test", city = "Moscow", slug = slug)
        setId(profile, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        return profile
    }

    @Test
    fun `generates non-empty PNG with valid header`() {
        val png = service.generateQrPng(testProfile())
        assertTrue(png.size > 100)
        // PNG magic bytes
        assertEquals(0x89.toByte(), png[0])
        assertEquals(0x50.toByte(), png[1]) // 'P'
        assertEquals(0x4E.toByte(), png[2]) // 'N'
        assertEquals(0x47.toByte(), png[3]) // 'G'
    }

    @Test
    fun `uses slug in URL when present`() {
        // Verify the URL builder uses slug — test indirectly via DeepLinkBuilder
        val url = deepLinkBuilder.masterProfileUrl(
            UUID.fromString("00000000-0000-0000-0000-000000000010"), "anna-beauty"
        )
        assertTrue(url.contains("/masters/anna-beauty"))
        assertFalse(url.contains("00000000"))
    }

    @Test
    fun `uses ID in URL when no slug`() {
        val url = deepLinkBuilder.masterProfileUrl(
            UUID.fromString("00000000-0000-0000-0000-000000000010"), null
        )
        assertTrue(url.contains("/masters/00000000-0000-0000-0000-000000000010"))
    }

    @Test
    fun `URL uses canonical DeepLinkBuilder path`() {
        val url = deepLinkBuilder.masterProfileUrl(
            UUID.fromString("00000000-0000-0000-0000-000000000010"), "test-slug"
        )
        assertEquals("https://qleex.com/masters/test-slug", url)
    }
}
