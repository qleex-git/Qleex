package com.qleex.content

import com.qleex.common.exception.NotFoundException
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class ContentControllerTest {

    private val studio: ContentStudioService = mock()
    private val user = testUser(id = UUID.randomUUID(), role = Role.MASTER)
    private val dto = GenerateContentRequestDto(platform = ContentPlatform.VK)
    private val sample = GeneratedContentDto(
        variants = listOf(ContentVariant("Дружелюбный", "💅 ... {link}")),
        bookingPath = "/masters/x", provider = "template",
    )

    @Test
    fun `404s while the feature is off (hard kill-switch)`() {
        val controller = ContentController(studio, ContentProperties(enabled = false))
        assertThrows(NotFoundException::class.java) { controller.generate(user, dto) }
    }

    @Test
    fun `delegates to the studio when enabled`() {
        val controller = ContentController(studio, ContentProperties(enabled = true))
        whenever(studio.generate(user, dto)).thenReturn(sample)

        val resp = controller.generate(user, dto)

        assertEquals(sample, resp.body!!.data)
        verify(studio).generate(user, dto)
    }
}
