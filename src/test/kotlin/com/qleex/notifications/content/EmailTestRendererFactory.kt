package com.qleex.notifications.content

import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver

// Shared builder for [EmailTemplateRenderer] in unit tests.
//
// Post-Phase-4b (ADR 0012): react-email is the only engine — every template
// is a `.tsx` source under `email-src/` rendered into `templates/email/`.
// The engine-flag plumbing is gone, so the renderer takes just the Thymeleaf
// engine + message source.
//
// `EmailTemplateRegistryAuditTest` remains the production-side gate that
// every template has a renderable source. This helper is purely a test-rig.
internal object EmailTestRendererFactory {

    fun buildRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 1
            // Post-Phase-4 — single template tree under templates/email/.
            resolvablePatterns = setOf("email/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ""
            templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 2
            // .txt companions live ONLY at templates/email/ (engine-independent).
            resolvablePatterns = setOf("email/*.txt")
        }
        val messageSource = ResourceBundleMessageSource().apply {
            setBasenames("messages/email/email", "messages/email/legal")
            setDefaultEncoding("UTF-8")
            setUseCodeAsDefaultMessage(false)
            setFallbackToSystemLocale(false)
        }
        val engine = SpringTemplateEngine().apply {
            addTemplateResolver(htmlResolver)
            addTemplateResolver(textResolver)
            setTemplateEngineMessageSource(messageSource)
        }
        return EmailTemplateRenderer(engine, messageSource)
    }
}
