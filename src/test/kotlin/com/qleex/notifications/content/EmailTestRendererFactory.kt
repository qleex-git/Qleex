package com.qleex.notifications.content

import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.io.File

// Shared builder for [EmailTemplateRenderer] in unit tests.
//
// Post-Phase-4 (ADR 0012 MJML retire): react-email is the only engine.
// Every template is a `.tsx` source under `email-src/` rendered into
// `templates/email/<name>.html`. The legacy MJML detection below now
// always resolves to the empty set (no `.mjml` sources remain), so every
// template routes to `REACT_EMAIL` — kept structurally until Phase 4b
// removes the engine-flag plumbing entirely.
//
// `EmailTemplateRegistryAuditTest` remains the production-side gate that
// every template has a renderable source. This helper is purely a test-rig.
internal object EmailTestRendererFactory {

    private val mjmlTemplateNames: Set<String> by lazy {
        File("src/main/resources/email-src")
            .listFiles { f -> f.isFile && f.name.endsWith(".mjml") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
    }

    private val rxTemplateNames: Set<String> by lazy {
        File("src/main/resources/email-src")
            .listFiles { f -> f.isFile && f.name.endsWith(".tsx") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
    }

    fun engineFlag(): EmailEngineFlag {
        // Route to RX ONLY for templates with no MJML source — MJML wins when
        // both exist, mirroring production's default `engine: mjml` + empty
        // `engine-by-template` map. Tests that assert content (snapshots, CTA,
        // accessibility) would break under a different engine choice.
        val rxOnly = rxTemplateNames - mjmlTemplateNames
        val props = EmailEngineProperties().apply {
            engineByTemplate = rxOnly.associateWith { EmailEngine.REACT_EMAIL }
        }
        return EmailEngineFlag(props)
    }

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
        return EmailTemplateRenderer(engine, messageSource, engineFlag())
    }
}
