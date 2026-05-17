# Email Migration Baseline (Phase 0.1 findings)

> Snapshot of the MJML email pipeline state as of 2026-05-18, captured
> before any react-email migration work begins. Used as the regression
> contract by `MjmlVsReactEmailSemanticDiffTest` and as the "did we
> regress?" reference at Phase 6.
>
> Companion plan: [`docs/plans/react-email-migration.md`](plans/react-email-migration.md).

## 1. Template inventory

- **34 top-level MJML templates** under `src/main/resources/email-src/`.
- **3 partials** under `_partials/`: `head_meta.mjml`, `header.mjml`,
  `legal_footer.mjml`.
- **34 compiled HTML files** under `src/main/resources/templates/email/`.
- **34 hand-written plain-text companions** (`.txt`) in same directory.
- **Perfect 1:1 pairing** — no orphan compiled HTML, no orphan .mjml
  source. Build script enforces this (`.txt` sibling check).

## 2. Compiled output sizes

Top 5 by byte size (all under the 80 KB build-time cap and the 102 KB
Gmail clip threshold):

| Template | Size |
|---|---|
| `gift-card-activated.html` | 30.2 KB |
| `payment-receipt.html` | 28.8 KB |
| `refund-receipt.html` | 27.0 KB |
| `email-change-alert.html` | 26.9 KB |
| `aftercare-instructions.html` | 26.4 KB |

Total: ~845 KB across all 34. Average ~25 KB per template.

**1.5× regression budget = 37.5 KB largest, ~38 KB 90th-percentile.**

## 3. Build performance baseline

- Build tool: Gradle 9.5.1 + gradle-node-plugin + Node 20.18.0.
- Cold (daemon warm-up + cache empty): not captured — `git status`
  clean after recompile confirms output is already deterministic
  against committed `.html`.
- Warm (one MJML touched, all 34 recompile via Node): **~1.7s
  wall-clock** total Gradle invocation; actual Node-side MJML compile
  step is sub-second.
- **`./gradlew compileEmailTemplates` is byte-deterministic today**
  — `git status src/main/resources/templates/email/` is empty after
  re-execution. The `verify-email-build-deterministic` CI gate would
  pass against current MJML without any changes.

**1.5× regression budget = ~2.5s wall-clock total for full recompile.**
Plenty of headroom for react-email's per-template render.

## 4. i18n properties

- **EN is the default**: `src/main/resources/messages/email/email.properties`
  (163 lines).
- **RU has explicit suffix**: `src/main/resources/messages/email/email_ru.properties`
  (157 lines).
- Plus `legal.properties` + `legal_ru.properties` for legal/footer
  text (not the focus of this migration).
- All loaded via Spring `ResourceBundleMessageSource` configured with
  `setDefaultEncoding("UTF-8")` and `useCodeAsDefaultMessage = false`
  (missing key → exception, not silent fallback).

### Key structure

Flat namespace, dot-separated:
- `<template-name>.subject` and `<template-name>.preview` — used by
  `EmailTemplateRenderer.kt:61` via
  `MessageSource.getMessage("$template.subject", null, locale)`.
- `<scope>.<field>` for shared body strings (e.g., `booking.master`,
  `booking.when`, `reschedule.was`) — used via Thymeleaf `[[#{key}]]`
  inline expression inside MJML templates.

## 5. Plural and date-format patterns — NONE in templates

**No ICU `{0,plural,one{...}other{...}}` patterns** in
`email.properties` or `email_ru.properties`. Zero occurrences.

**No Thymeleaf `${#temporals.format(...)}` or `${#numbers.format(...)}`
calls** in MJML templates. Zero occurrences.

**All date/number/plural formatting happens server-side in Kotlin**
before strings reach the template context. Templates only do simple
substitution.

Implication for react-email migration: the `<I18n>` bridge component
does NOT need an `args` prop today. Plurals are pre-formatted in
Kotlin (e.g., `LifecycleEmailService.kt:71` hardcodes
`if (isRu) "Пароль изменён" else "Your password was changed"`). The
plan's plural-args design is forward-looking; not required for Wave
3.3 reminders today.

## 6. Image inventory

- **Single `<mj-image>` tag** in `_partials/header.mjml:8-15`:
  ```html
  <mj-image src="https://qleex.com/email-assets/qleex-logo-violet.png"
            alt="Qleex" width="120px" height="36px" align="left" />
  ```
- **No raw `<img>` tags** in any MJML template (including partials).
- **No base64 `data:image/*` URLs**.
- **No CID-attached images** (`src="cid:..."`).
- **Image hosting**: `https://qleex.com/email-assets/` subpath on the
  root `qleex.com` domain. No `static.qleex.com` infrastructure.

Implication: ADR Option A (extend `Header` component to emit BOTH a
CID logo AND a hosted fallback) is cheap to implement and high-payoff
for Yandex Mail / Mail.ru recipients who default to "images blocked
for new senders."

## 7. Thymeleaf attributes used inside templates

All `th:*` attribute usages mapped (sorted alphabetically):

| Attribute | Count | Templates touched | Plan position |
|---|---|---|---|
| `th:each` | small | daily-summary, gift-card | NEW Phase 1 — iteration bridge |
| `th:href` | many | most templates with CTA | EXISTING — `href="THYMELEAF:..."` → `th:href="${...}"` post-process |
| `th:if` | many | conditional show | NEW Phase 1 |
| `th:style` | **1** | `daily-summary.mjml:75` (iteration-conditional pick between 2 fixed style strings) | NOT a sentinel position — subsumed by `<Each>` iteration metadata + native JSX style. See ADR 0012 |
| `th:unless` | small | conditional hide | NEW Phase 1 |
| `th:utext` | **1** | `gift-card-activated.mjml:66` | See §8 below |

Plus Thymeleaf inline expressions in text nodes:

- **`[[#{key}]]`** — i18n MessageSource lookup. **68 occurrences across
  25 templates.** Dominant pattern for body text translation. Examples:
  - `[[#{otpLogin.heading}]]` in `otp-login.mjml:35`
  - `[[#{bookingConfirmed.intro}]]` in `booking-confirmed.mjml:21`
  - `[[#{booking.master}]]` (shared key reused across multiple
    templates).
- **`[[${var}]]`** — context variable substitution. Used throughout
  for dynamic values (master name, time, etc.).

**Implication: the Thymeleaf-bridge contract needs 6 sentinel
positions** (not 6 in v3/v4 of the plan said exactly — but the
position SET is different; the audit dropped `th:style` and added
`th:each` + `th:unless` + the two `[[...]]` inline forms):

1. `[[${var}]]` — text-node context variable
2. `[[#{key}]]` — text-node i18n key
3. `href="THYMELEAF:..."` → `th:href="${...}"` (existing)
4. `th:if="${...}"` — conditional show
5. `th:unless="${...}"` — conditional hide
6. `th:each="x : ${xs}"` — iteration

`th:style` is NOT a sentinel position — its single use at
`daily-summary.mjml:75` is iteration-conditional pick between two
fixed style strings, which translates to native JSX style objects
inside the `<Each>` iteration block (no sentinel needed).

`th:utext` does NOT need a position; it must be removed by replacing
with a React-native pattern (server-side splits multiline string into
JSX `<br/>`-separated lines, eliminating the unsafe-by-default
attribute).

## 8. `th:utext` audit — single legitimate use

`gift-card-activated.mjml:66`:
```html
<span th:utext="${personalMessage}">Сообщение</span>
```

`personalMessage` is the gift-card buyer's free-form message to the
recipient. **Sanitized server-side** at
`LifecycleEmailService.kt:294-295`:
```kotlin
val personalMessageHtml = personalMessage?.takeIf { it.isNotBlank() }
    ?.let { org.springframework.web.util.HtmlUtils.htmlEscape(it).replace("\n", "<br>") }
```

The `\n → <br>` substitution after HTML-escaping is why `th:utext`
(not `th:text`) is needed — otherwise the `<br>` would render as
literal text.

**Migration plan**: replace with React-native pattern at the call
site. Pass `personalMessage` as the **raw** (unescaped) string + add
a `personalMessageLines: List<String>` derived from `splitToLines()`.
The react-email `<GiftMessage>` component renders the lines with
React's native `<br/>` between each (auto-escaped):

```tsx
{personalMessageLines.map((line, i) => (
  <Fragment key={i}>{line}{i < lines.length - 1 && <br />}</Fragment>
))}
```

This eliminates the only `th:utext` from migrated templates while
preserving render fidelity. Plan invariant #6 ("no `th:utext` in
migrated templates") holds.

## 9. Yandex Postbox HTML constraints (researched 2026-05-18)

From [YC Postbox docs](https://yandex.cloud/en/docs/postbox/concepts/limits)
+ [SendEmail API ref](https://yandex.cloud/en/docs/postbox/aws-compatible-api/api-ref/send-email):

| Constraint | Value | Source |
|---|---|---|
| Total email size (with attachments) | 10 MB | Limits page |
| Recipients per email | 50 | Limits page |
| Send rate (default; raisable) | 1 / sec | Limits page |
| Daily volume (default; raisable) | 200 / 24h | Limits page |
| Configuration sets per cloud | 5 | Limits page |
| Raw MIME line length | 1000 chars | API ref |
| HTML body specific size | NOT documented separately | n/a |
| Required `<a>` attributes for tracking | NOT documented | n/a |
| `<style>` block handling | NOT documented | n/a |

### Implications for migration

- **10 MB total >> 80 KB HTML cap** — our build-time cap is the
  binding constraint, not Postbox's. Migration cannot regress through
  this gate (the cap check stays).
- **Raw MIME 1000-char line length** — we use the HTML body type via
  AWS SES v2 SDK (not raw MIME), so this doesn't apply to our send
  path. Confirmed via `YandexPostboxEmailProvider.kt` reading.
- **Link rewriting for click-tracking is undocumented** by Postbox.
  Today this is moot: we send everything through
  `TRANSACTIONAL_UNTRACKED` configuration set (Open/Click events not
  emitted at all, per the three invariants in
  `~/.claude/rules/common/email-templating.md`). §11.5 Phase B
  (dedicated `broadcast-tracked` config set) is deferred to v2.
- **Risk deferred to §11.5 Phase B**: when TRACKED is activated,
  Postbox link-rewriting may interact with react-email's `<a>` HTML
  shape. Phase B activation must include a tracking-parity verification
  step (send 1 internal message via TRACKED, inspect Postbox dashboard
  for link-rewriting + open-pixel insertion). This belongs in the
  §11.5 Phase B plan, NOT in this migration plan.

### Action items added to ADR 0012

- Document the 10 MB Postbox cap and our 80 KB build cap as separate
  layers.
- Mark TRACKED-config-set parity as a §11.5 Phase B prerequisite,
  not a migration gate.
- If §11.5 Phase B is unblocked before migration completes, snapshot
  link-rewriting behaviour on MJML output as a baseline.

## 10. Existing test surface (re-confirmed)

| Test | Status | Location | Asserts |
|---|---|---|---|
| `EmailTemplateRendererTest` | EXISTS | `src/test/kotlin/com/qleex/notifications/content/` | 8 headers, subject non-blank, preview non-blank, `<title>` matches subject, plain-text has no HTML tags, Message-ID deterministic. Parametrised over template × locale (RU + EN). |
| `EmailHtmlSnapshotTest` | EXISTS | same dir | 68 golden snapshots in `src/test/resources/email-snapshots/` (34 × 2 locales). Deterministic seed via fixed `deliveryId` + `unsubscribeUrl` + `EmailPreviewFixtures.seedModel()`. |
| `EmailAccessibilityTest` | EXISTS | same dir | WCAG-AA: `<html lang>`, every `<img>` has alt, heading order, anchor text. Plan should NOT recreate. |

## 11. Render-failure metric

`email.render.error{template, reason}` counter exists in
`LifecycleEmailService.kt` (and likely other callers — full sweep
deferred to Phase 0.4 implementation). Plan extends with `engine +
locale` tags rather than introducing a parallel counter; existing
dashboards survive.

## 12. ADR numbering

Latest: `0011-marketing-consent-gate-campaign-extension.md`.
**Next available: `0012`.** This migration's ADR is `0012-react-email-migration.md`.

## 13. Open questions for ADR 0012

These are deferred decisions, not blockers:

1. **Image strategy**: ADR Option A (CID logo + hosted fallback,
   keeping `qleex.com/email-assets/` subpath) recommended. Alternative
   B (stand up `static.qleex.com` with DKIM-aligned reverse DNS) is
   more work; defer to separate infra plan.
2. **npm registry proxy**: defer to separate plan
   (`infra-plan.md` follow-up). Acceptable risk for this migration to
   remain on public npm given existing MJML chain has same dependency.
3. **Phase 5 destination shape**: NEW repo `qleex-git/email-components`
   consumed via `npm install git+ssh://...#<sha>` SHA-pin. Vendored
   `vendor/email-components/` fallback in each consumer repo.

These get final decisions when ADR 0012 is written (next task).
