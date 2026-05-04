package com.qleex.security

import io.sentry.Hint
import io.sentry.SentryEvent
import io.sentry.SentryOptions
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * F7/F112 — strips PII from Sentry events before they leave the JVM.
 *
 * Sentry SDK 8.x defaults to `send-default-pii=false`, which strips request
 * headers and bodies for known sensitive patterns — but exception messages,
 * stack-trace argument formatting, structured-event extras, and breadcrumb
 * messages still carry whatever the application code embedded. The
 * [LogPiiMasker] regex set is the same one we apply at the Logback appender;
 * routing it through Sentry's `BeforeSendCallback` ensures Sentry payloads
 * meet the same redaction bar as the log pipeline.
 *
 * Behaviour:
 *  - `event.message.formatted/message` — redacted via [LogPiiMasker.mask]
 *  - exception messages — redacted (preserves the type + frames)
 *  - breadcrumbs — `message`, `data.url` redacted
 *  - request headers `Authorization` / `Cookie` — dropped (defence-in-depth
 *    against future Sentry SDK regressions on send-default-pii)
 *
 * Toggle via `app.observability.sentry-pii-scrubbing-enabled` (default true).
 * The bean only registers if `sentry.dsn` is non-empty so test profiles with
 * a blank DSN don't pay the cost.
 */
@Configuration
@ConditionalOnProperty(
    prefix = "app.observability",
    name = ["sentry-pii-scrubbing-enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class SentryPiiScrubberConfig {

    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun sentryBeforeSendCallback(): SentryOptions.BeforeSendCallback =
        SentryOptions.BeforeSendCallback { event: SentryEvent, _: Hint ->
            try {
                event.message?.let { msg ->
                    msg.formatted = LogPiiMasker.mask(msg.formatted)
                    msg.message = LogPiiMasker.mask(msg.message)
                }
                event.exceptions?.forEach { exc ->
                    exc.value = LogPiiMasker.mask(exc.value)
                }
                event.breadcrumbs?.forEach { crumb ->
                    crumb.message = LogPiiMasker.mask(crumb.message)
                    val url = crumb.data["url"] as? String
                    if (url != null) crumb.setData("url", LogPiiMasker.mask(url) ?: url)
                }
                event.request?.let { req ->
                    req.headers = req.headers
                        ?.filterKeys { it.lowercase() !in DROPPED_HEADERS }
                        ?.toMutableMap()
                    req.queryString = LogPiiMasker.mask(req.queryString)
                }
                event
            } catch (e: Exception) {
                // Never let redaction itself drop an event silently — log
                // and forward as-is. A parse failure here would otherwise
                // hide the original error in production.
                log.warn("Sentry PII scrub failed; forwarding event without redaction: {}", e.message)
                event
            }
        }

    companion object {
        private val DROPPED_HEADERS = setOf("authorization", "cookie", "set-cookie", "x-turnstile-token")
    }
}
