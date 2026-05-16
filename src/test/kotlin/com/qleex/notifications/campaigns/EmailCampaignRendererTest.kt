package com.qleex.notifications.campaigns

import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.users.enums.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class EmailCampaignRendererTest {

    private val templateRenderer: EmailTemplateRenderer = mock()
    private val renderer = EmailCampaignRenderer(templateRenderer)

    private val campaign = EmailCampaign(
        title = "Spring sale", subject = "30% off all colouring",
        bodyHtmlSanitized = "<p>Hi! <b>30%</b> off colouring this month.</p><p>Visit <a href=\"https://qleex.com\">qleex.com</a>.</p>",
        createdByEmailSnapshot = "a@q.com", createdByRoleSnapshot = "ADMIN",
    )

    @Test
    fun `render — template fixed to campaign-body, locale derived from recipient language`() {
        val deliveryId = UUID.randomUUID()
        whenever(templateRenderer.render(org.mockito.kotlin.any())).thenReturn(stubContent())

        renderer.render(campaign, Language.EN, deliveryId, unsubscribeUrl = "https://q.com/u")

        val cap = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(templateRenderer).render(cap.capture())
        val input = cap.firstValue
        assertEquals(EmailCampaignRenderer.TEMPLATE, input.template)
        assertEquals("en", input.locale.language)
        assertEquals(deliveryId, input.deliveryId)
        assertEquals("https://q.com/u", input.unsubscribeUrl)
        assertEquals(EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED, input.autoSubmittedKind)
    }

    @Test
    fun `render — model contains subject, bodyHtml, bodyPlain`() {
        whenever(templateRenderer.render(org.mockito.kotlin.any())).thenReturn(stubContent())
        renderer.render(campaign, Language.RU, UUID.randomUUID(), unsubscribeUrl = "x")

        val cap = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(templateRenderer).render(cap.capture())
        val model = cap.firstValue.model
        assertEquals(campaign.subject, model["subject"])
        assertEquals(campaign.bodyHtmlSanitized, model["bodyHtml"])
        assertNotNull(model["bodyPlain"])
    }

    @Test
    fun `render — bodyPlain strips script-free HTML and inserts line breaks`() {
        val c = campaign.copy(
            bodyHtmlSanitized = "<p>Line one.</p><p>Line two.</p><br><b>Bold</b> mixed.",
        )
        whenever(templateRenderer.render(org.mockito.kotlin.any())).thenReturn(stubContent())
        renderer.render(c, Language.EN, UUID.randomUUID(), "x")

        val cap = argumentCaptor<EmailTemplateRenderer.RenderInput>()
        verify(templateRenderer).render(cap.capture())
        val plain = cap.firstValue.model["bodyPlain"] as String
        assertTrue(plain.contains("Line one."), "plain missing 'Line one.': $plain")
        assertTrue(plain.contains("Line two."), "plain missing 'Line two.': $plain")
        assertTrue(plain.contains("Bold mixed."), "plain missing bold text: $plain")
        assertTrue(!plain.contains("<"), "plain still has tags: $plain")
    }

    private fun stubContent() = EmailContent(
        subject = "x", htmlBody = "<p>x</p>", plainBody = "x", previewText = "x",
        headers = mapOf("List-Unsubscribe" to "<mailto:u@q.com>"),
    )

    /** Extension that returns a defensive copy of [EmailCampaign] for test mutability. */
    private fun EmailCampaign.copy(bodyHtmlSanitized: String) = EmailCampaign(
        title = this.title, subject = this.subject, bodyHtmlSanitized = bodyHtmlSanitized,
        createdByEmailSnapshot = this.createdByEmailSnapshot,
        createdByRoleSnapshot = this.createdByRoleSnapshot,
    )
}
