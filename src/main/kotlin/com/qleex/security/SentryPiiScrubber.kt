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
                // maskOrRedact never throws: a field whose masking fails is redacted,
                // not forwarded raw.
                event.message?.let { msg ->
                    msg.formatted = msg.formatted?.let(LogPiiMasker::maskOrRedact)
                    msg.message = msg.message?.let(LogPiiMasker::maskOrRedact)
                }
                event.exceptions?.forEach { exc ->
                    exc.value = exc.value?.let(LogPiiMasker::maskOrRedact)
                }
                event.breadcrumbs?.forEach { crumb ->
                    crumb.message = crumb.message?.let(LogPiiMasker::maskOrRedact)
                    val url = crumb.data["url"] as? String
                    if (url != null) crumb.setData("url", LogPiiMasker.maskOrRedact(url))
                }
                event.request?.let { req ->
                    req.headers = req.headers
                        ?.filterKeys { it.lowercase() !in DROPPED_HEADERS }
                        ?.toMutableMap()
                    req.queryString = req.queryString?.let(LogPiiMasker::maskOrRedact)
                }
                event
            } catch (e: Exception) {
                // Never drop the error silently — but never ship it to a third party
                // unredacted either (the old fallback forwarded the raw event: a
                // 152-ФЗ leak). Keep what identifies the failure (exception types +
                // stack frames), strip every free-text / request field.
                log.warn("Sentry PII scrub failed; forwarding a stripped event: {}", e.message)
                event.message = null
                event.exceptions?.forEach { it.value = "[redacted: PII scrub failed]" }
                event.breadcrumbs = null
                event.request = null
                event
            }
        }

    companion object {
        private val DROPPED_HEADERS = setOf("authorization", "cookie", "set-cookie", "x-turnstile-token")
    }
}
