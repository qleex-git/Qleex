package com.qleex.notifications.content

import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.spring6.templateresolver.SpringResourceTemplateResolver
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ITemplateResolver

/**
 * Wires Thymeleaf for email rendering.
 *
 *  - HTML resolver (`order = 1`)  → resolves `email/<name>` against the compiled MJML output at
 *    `classpath:/templates/email/<name>.html`. Templates are produced at build-time by the
 *    `compileEmailTemplates` Gradle task; runtime caching is profile-driven (off in dev for hot
 *    reload, on in prod for throughput).
 *  - TEXT resolver (`order = 2`)  → resolves `email/<name>.txt` against the hand-written plain-
 *    text companions at `classpath:/templates/email/<name>.txt`. Mode = TEXT so `[[${var}]]` is
 *    substituted as plain text without any HTML escaping.
 *
 *  Both resolvers register against the same `SpringTemplateEngine` so a single
 *  `EmailTemplateRenderer` instance can render either flavour without inspecting the requested
 *  template's mode.
 *
 * The `MessageSource` is bound here too, so the i18n message bundles
 * (`messages/email/email_{ru,en}.properties` etc.) are wired automatically on every render.
 *
 * `useCodeAsDefaultMessage = false` is intentional: a missing key is a programming error and
 * will throw `NoSuchMessageException` at render time, which surfaces in tests
 * (every template × locale × role combination is asserted).
 */
@Configuration
class EmailTemplateConfig {
    @Bean
    fun emailHtmlTemplateResolver(): ITemplateResolver {
        val resolver = SpringResourceTemplateResolver()
        // Prefix is `classpath:/templates/` — the template name passed by the renderer carries
        // the `email/` segment (`email/booking-confirmed`). Suffix `.html` is appended at
        // resolution time. Final resolved path: `classpath:/templates/email/<name>.html`.
        // Earlier we doubled the `email/` segment (prefix `classpath:/templates/email/` +
        // template name `email/<name>` = `classpath:/templates/email/email/<name>.html`,
        // ResourceNotFoundException at runtime). Fixed.
        resolver.prefix = "classpath:/templates/"
        resolver.suffix = ".html"
        resolver.templateMode = TemplateMode.HTML
        resolver.characterEncoding = "UTF-8"
        // Cache disabled in non-prod via Spring property `spring.thymeleaf.cache=false` —
        // we rely on Spring Boot's default Thymeleaf cache toggling rather than re-implementing
        // it here. The default in production = cached, in local/test/e2e = uncached.
        resolver.isCacheable = true
        resolver.order = 1
        // Match e.g. `email/booking-confirmed`. Avoids the resolver picking up unrelated paths
        // like `email/something.txt` (the TEXT resolver below owns those).
        resolver.resolvablePatterns = setOf("email/*")
        return resolver
    }

    @Bean
    fun emailTextTemplateResolver(): ITemplateResolver {
        val resolver = SpringResourceTemplateResolver()
        // Same prefix as the HTML resolver. The template name passed by the renderer for the
        // text companion already ends in `.txt` (`email/booking-confirmed.txt`); empty suffix
        // means we resolve to `classpath:/templates/email/<name>.txt` directly.
        resolver.prefix = "classpath:/templates/"
        resolver.suffix = ""
        resolver.templateMode = TemplateMode.TEXT
        resolver.characterEncoding = "UTF-8"
        resolver.isCacheable = true
        resolver.order = 2
        resolver.resolvablePatterns = setOf("email/*.txt")
        return resolver
    }

    @Bean
    fun emailTemplateEngine(
        emailHtmlTemplateResolver: ITemplateResolver,
        emailTextTemplateResolver: ITemplateResolver,
        emailMessageSource: MessageSource,
    ): SpringTemplateEngine {
        val engine = SpringTemplateEngine()
        engine.addTemplateResolver(emailHtmlTemplateResolver)
        engine.addTemplateResolver(emailTextTemplateResolver)
        engine.setTemplateEngineMessageSource(emailMessageSource)
        return engine
    }

    /**
     * i18n bundles for email content. Two basenames keep concerns separated:
     *  - `messages/email/email`   — per-template subject / heading / intro / cta strings
     *  - `messages/email/legal`   — footer-shared strings (privacy / terms link labels, reasons
     *    for receipt by category, manage-notifications labels)
     *
     * `useCodeAsDefaultMessage = false` makes a missing key a hard render-time failure, caught
     * by the snapshot + accessibility tests for every (template × locale) combination.
     */
    @Bean
    fun emailMessageSource(): MessageSource {
        val ms = ResourceBundleMessageSource()
        ms.setBasenames("messages/email/email", "messages/email/legal")
        ms.setDefaultEncoding("UTF-8")
        ms.setUseCodeAsDefaultMessage(false)
        ms.setFallbackToSystemLocale(false)
        return ms
    }
}
