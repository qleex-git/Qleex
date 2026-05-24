package com.qleex.notifications.content

import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.io.File

// Shared builder for [EmailTemplateRenderer] in unit tests.
//
// Replaces the 5+ per-test `buildRenderer()` duplicates that hardcoded the
// MJML-only resolvable-patterns set. After the react-email migration
// (ADR 0012), many templates exist only as .tsx sources rendered into
// `templates/email-rx/<name>.html`; pinning tests to the MJML resolver
// broke them with `TemplateInputException: templates/email/<name>.html`.
//
// This helper:
//  1. Resolves BOTH `email` and `email-rx` template subpaths.
//  2. Auto-detects each template's engine from the filesystem
//     (`email-src-rx/<name>.tsx` present → `REACT_EMAIL`; else `MJML`).
//     Mirrors what `EmailEngineFlag.resolve()` would do at runtime once
//     production's `app.email.engine-by-template` map is populated for the
//     migrated templates, BUT keeps tests honest about which engine
//     actually owns each template today.
//
// If a new template only has a `.tsx` (no MJML) and you forget to add it
// to `app.email.engine-by-template` in `application.yml`, production
// still defaults to MJML and crashes at first send. The
// `EmailTemplateRegistryAuditTest` is the production-side gate for that.
// This helper is purely a test-rig.
internal object EmailTestRendererFactory {

    private val mjmlTemplateNames: Set<String> by lazy {
        File("src/main/resources/email-src")
            .listFiles { f -> f.isFile && f.name.endsWith(".mjml") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
    }

    private val rxTemplateNames: Set<String> by lazy {
        File("src/main/resources/email-src-rx")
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
            // ADR 0012 — both prefixes for the parallel-pipelines window.
            resolvablePatterns = setOf("email/*", "email-rx/*")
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
