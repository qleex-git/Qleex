package com.qleex.notifications

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * PR-39 §10.3 — log-line discipline regression guard.
 *
 * Plan §10.3 mandates two invariants for every log line in the email
 * pipeline (render → send → webhook → engagement):
 *  1. NEVER a raw email-address literal in the log template — masked
 *     via [com.qleex.notifications.contact.PiiMasker] if it must appear
 *     at all.
 *  2. `deliveryId` correlation field present whenever a
 *     [com.qleex.notifications.entity.NotificationDelivery] row is in
 *     scope.
 *
 * **Known blind spot — template-only scanning**: this test inspects the
 * static log-template strings, NOT the runtime values. A call shaped
 * `log.info("send to={}", email)` will pass even when `email` is a
 * raw address at runtime. The PR-39 review (HIGH-1) flagged exactly
 * this pattern in `EmailCanaryScheduler` + `PostboxWebhookEventDispatcher`
 * canary path — fixed by wrapping the value in `PiiMasker.maskEmail(...)`.
 * Maintainer's eye remains the canonical enforcement for value-side
 * leaks; this test catches the easier template-side class.
 *
 * This test scans every `.kt` file under
 * `src/main/kotlin/com/qleex/notifications` for obvious violations of (1):
 *  - A `log.{info,warn,error,debug}(` call whose first-arg string
 *    literal contains an `@` character (heuristic — `@` is a strong
 *    proxy for a raw email being baked into the template at the source
 *    rather than passed as a masked variable).
 *
 * (2) is enforced manually at PR-review time; a static-analysis check
 * would require flow-sensitive analysis of which `delivery: ...` is in
 * scope when each log fires, which is beyond grep's reach. This file's
 * companion KDoc on `BookingEmailSmsNotificationHandler.deliverChannel`
 * carries the canonical example.
 *
 * Whitelist: paths under this file's own package are skipped so the
 * test's own regex literals don't trigger a self-positive.
 */
class EmailLogDisciplineTest {

    @Test
    fun `no log template inlines a raw email-address literal`() {
        val notificationsDir = Path.of("src/main/kotlin/com/qleex/notifications")
        val violations = mutableListOf<String>()

        Files.walk(notificationsDir).use { stream ->
            stream
                .filter { it.isRegularFile() && it.extension == "kt" }
                .forEach { path ->
                    val text = path.readText(Charsets.UTF_8)
                    val matches = LOG_TEMPLATE_PATTERN.findAll(text)
                    for (match in matches) {
                        val template = match.groupValues[1]
                        // The heuristic catches raw email-address shape:
                        // word-character on BOTH sides of an `@`. This
                        // excludes meta-validation messages like
                        // `"sink-recipient is missing '@'"` (quoted bare
                        // `@`) but catches real leaks like
                        // `"send failed for alice@example.com"`.
                        if (EMAIL_LITERAL_SHAPE.containsMatchIn(template)) {
                            val lineNum = text.substring(0, match.range.first).count { it == '\n' } + 1
                            violations.add("$path:$lineNum  → template contains email literal: \"$template\"")
                        }
                    }
                }
        }

        assertTrue(violations.isEmpty()) {
            buildString {
                appendLine("Email-pipeline log discipline (PR-39 §10.3) violated by ${violations.size} log call(s):")
                violations.forEach { appendLine("  - $it") }
                appendLine()
                appendLine("Fix: replace the inline email literal with a `PiiMasker.maskEmail(...)` ")
                appendLine("substitution, or remove the address from the log line entirely. The recipient ")
                appendLine("masked form (`a***@example.com`) preserves debug value without leaking PII.")
            }
        }
    }

    private companion object {
        // Matches `log.<level>(` followed by the first-argument string
        // literal. Stops at the first unescaped closing quote. Returns
        // the literal content as group 1. Using a regular (non-raw)
        // string here because a raw triple-quoted Kotlin string cannot
        // cleanly embed a literal trailing `"` followed by the closing
        // `"""` — the four-quote sequence ambiguates the parse.
        private val LOG_TEMPLATE_PATTERN: Regex = Regex(
            "log\\.(?:info|warn|error|debug|trace)\\s*\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"",
        )

        // Email-address shape: word-character `@` word-character. Catches
        // `alice@example.com` (a real leak) but not `'@'` (a meta message
        // referring to the at-sign as a character).
        private val EMAIL_LITERAL_SHAPE: Regex = Regex("\\w@\\w")
    }
}
