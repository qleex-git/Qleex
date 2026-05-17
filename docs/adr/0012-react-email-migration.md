# 0012. MJML → react-email migration with build-time render + Thymeleaf bridge

Date: 2026-05-18
Status: Accepted (Phase 0 + Phase 1 GATE only; Phase 2+ blocked on GATE
guardrails per `docs/plans/react-email-migration.md`)

## Context

The Qleex email pipeline today renders MJML templates at build time to
HTML committed under `src/main/resources/templates/email/`. Spring's
Thymeleaf engine substitutes `${var}` + `#{key}` at send time. The HTML
ships through Yandex Postbox (AWS SES v2-compatible). The two
configuration sets `TRANSACTIONAL_TRACKED` / `TRANSACTIONAL_UNTRACKED`
enforce analytics-consent gating at infrastructure level. All wire-level
guarantees — eight compliance headers, HMAC-signed webhooks, consent
gating — live OUTSIDE the template engine.

Two Dependabot alerts on the MJML build chain (mjml@4.15.3 mj-include
path traversal, html-minifier@4.0.0 ReDoS) prompted a comparison of
alternatives. CVE silencing alone is not exploitable in our setup
(build-time only, controlled inputs, `minify: false`). But the
migration question stands on its own merits:

- **Marketing-volume curve**: §11.5 Phase G scales campaigns from 5
  internal recipients to 10 000/campaign over weeks. Every template
  shipped on MJML before this ramp is one we'd later migrate against
  a live prod base, or leave on an unmaintained engine indefinitely.
- **Shared component library with qleex-web**: today's MJML duplicates
  brand tokens (violet `#7C3AED`, gold `#D4AF37`, Inter/Lora) by hand
  against the Next.js design system. After migration + Phase 5, web
  and email share `@qleex/email-components`.
- **Maintenance**: react-email is funded by Resend, releases monthly.
  MJML upstream maintenance has slowed.
- **DX**: TSX components vs MJML XML soup.

Three architectural options were on the table.

### Option A — Build-time react-email render preserving Thymeleaf placeholders (chosen)

Each `.tsx` template renders to HTML at `./gradlew compileEmailTemplates`
time. Output contains Thymeleaf placeholders (`th:href="${ctaUrl}"`,
`[[#{key}]]`, `[[${var}]]`) that Spring resolves at send time. Output
is committed for PR review. Runtime shape is unchanged: JVM-only deploy,
no Node sidecar. The three load-bearing invariants (consent, HMAC,
8 headers) sit outside the template engine and are preserved by
definition.

Pros:
- Atomic per-template migration; per-template engine override allows
  surgical rollback without code change.
- HTML stays reviewable in PR (the audit trail engineers depend on at
  2 am).
- Runtime shape unchanged → no operational surface area added.
- Phase 1 GATE off-ramp is cheap (Phase 0 baseline + audit work reusable
  if migration aborts).

Cons:
- The build-time render with Thymeleaf placeholders is unusual for
  react-email (its normal mode is runtime render with values baked in).
  We must specify a Thymeleaf-bridge contract for every placement
  position the templates currently use.
- React's `useId` / hydration markers can introduce non-determinism;
  needs a deterministic-build CI gate.

### Option B — Runtime react-email via Node sidecar (rejected)

Spring HTTP-calls a Node service for each render. JVM-only deployment
shape lost; HTML reviewability lost (output is ephemeral). Adds an
extra service to monitor.

### Option C — Runtime react-email via embedded JS engine (rejected)

GraalVM JS / Nashorn cannot run react-email's React tree reliably.
Tried in spike — fails on `useId`, `Symbol.for('react.element')`
intrinsics.

### Option D — Stay on MJML, dismiss CVEs (kept as off-ramp)

Dismiss both Dependabot alerts with `not_used` reason: "build-time only,
`minify: false`, controlled inputs." Defer migration to post-launch.
This is the documented Phase 1 GATE off-ramp if Outlook MSO or Yandex
Mail parity testing fails on the pilot templates.

## Decision

**Adopt Option A** with the guardrails detailed in
`docs/plans/react-email-migration.md`:

1. **Parallel pipelines through Phases 1-3**: MJML and react-email
   outputs co-exist on disk in `templates/email/` and `templates/email-rx/`.
   `app.email.engine = mjml | react_email` + `app.email.engineByTemplate.<name>`
   override map chooses Spring's read path at runtime. Engine flip is a
   config reload, not a deploy.

2. **Frozen snapshot baseline**: the existing 68 committed snapshots
   under `src/test/resources/email-snapshots/` ARE the regression
   contract. `MjmlVsReactEmailSemanticDiffTest` does jsoup-normalised
   DOM diff between baseline and react-email output per (template ×
   locale). Test self-destructs at Phase 4 retirement.

3. **Phase 1 GATE on Outlook + Yandex Mail**: three pilot templates
   (`otp-login`, `booking-confirmed`, `reminder-1h`) × 7 clients ×
   2 locales × 2 image-toggles = 84 manual data points before mass
   migration. Two-eyes signoff (Kirill + Claude pair-review). If
   Outlook 2019 Windows OR Yandex Mail web/iOS regress → off-ramp
   to Option D.

4. **14-day production soak before Phase 4 retirement**: `email-migration-soak-status`
   Grafana panel must be green for 14 consecutive days (zero
   `email.render.error`, no per-template bounce regression > 1pp, zero
   open `email-render-regression` issues, zero per-template `mjml`
   overrides) before MJML directory is deleted.

## Verified context (audit findings 2026-05-18)

See `docs/email-migration-baseline.md` for the full inventory. Critical
load-bearing facts that shaped this ADR:

- **34 templates** + 3 partials. All paired with `.html` + hand-written
  `.txt`.
- **i18n filenames**: `messages/email/email.properties` (EN default) +
  `messages/email/email_ru.properties` (RU explicit). EN is the default
  (not RU as v3 of the plan assumed).
- **No ICU plurals**, **no Thymeleaf date/number format strings** in
  templates. All formatting happens server-side in Kotlin before
  values reach the template context. `<I18n args>` bridge is forward-
  looking, not required for any current template.
- **Single hosted image**: `https://qleex.com/email-assets/qleex-logo-violet.png`.
  No CID, no base64. Image strategy decision below.
- **Thymeleaf attributes used**: `th:each`, `th:href`, `th:if`, `th:style`,
  `th:unless`, `th:utext` (1 use, see below). Plus `[[#{key}]]` (68
  uses in 25 templates) and `[[${var}]]` (many).
- **`th:utext`** appears once at `gift-card-activated.mjml:66` for the
  buyer's free-form `personalMessage`. Sanitized server-side at
  `LifecycleEmailService.kt:294-295` via `HtmlUtils.htmlEscape() +
  \n→<br>`. Migration replaces this with a React-native pattern that
  splits-on-newlines and emits native `<br/>` between segments,
  eliminating the only `th:utext` from migrated templates. Plan
  invariant #6 ("no `th:utext` in migrated templates") holds.
- **`EmailHtmlSnapshotTest`, `EmailTemplateRendererTest`, `EmailAccessibilityTest`**
  already exist. The `email.render.error{template,reason}` counter
  already exists in `LifecycleEmailService` callers. Plan extends with
  `engine + locale` tags rather than introducing parallel counters.
- **`audit_events.action`** is free-form TEXT (no CHECK constraint per
  `V1__init.sql:5`). Adding `EMAIL_ENGINE_FLIPPED` and
  `EMAIL_TEMPLATE_OVERRIDE_CHANGED` to `DomainEventType` is a Kotlin
  enum change with no Flyway migration.
- **`AuditService.log(...)`** is the API for audit emission. 9 fields:
  `action, actorId, entityType, entityId, metadata, ipAddress,
  userAgent, reason, requestId`.
- **CI already has a deterministic-build check**: backend-ci.yml's
  "Email templates compiled-vs-source drift guard" step recompiles
  MJML and asserts `git diff` is empty. Reused for the Phase 0
  deterministic-build gate.
- **Yandex Postbox limits**: 10 MB total email size, 50 recipients,
  1 email/sec default rate, 200/24h default volume, 5 config sets.
  No HTML body-specific size beyond the 10 MB envelope. No documented
  `<a>` link-rewriting attribute requirements. `<style>` block handling
  undocumented. Today we use `TRANSACTIONAL_UNTRACKED` only — open/click
  tracking is not exercised — so link rewriting doesn't affect us.
  When §11.5 Phase B activates a TRACKED config set, parity verification
  belongs in that plan, not this one.

## Thymeleaf-bridge contract (7 positions)

Audit confirmed the templates use 7 distinct Thymeleaf positions, not
the 6 v3 of the plan listed (`th:each` and `th:style` were missing).
Phase 1 implements 7 bridge functions + a leak detector + a fuzz test
(1000 random contexts).

| Position | Current MJML | react-email TSX | Post-process |
|---|---|---|---|
| Text-node i18n | `[[#{otpLogin.heading}]]` | `<I18n k="otpLogin.heading" />` | emit `<!--TH:i18n:otpLogin.heading-->` → `<span th:text="#{otpLogin.heading}"></span>` |
| Text-node variable | `[[${heading}]]` | `<Var k="heading" />` | emit `<!--TH:text:heading-->` → `<span th:text="${heading}"></span>` |
| Href attribute | `href="THYMELEAF:ctaUrl"` | `<a href={TH.attr('ctaUrl')}>` | unchanged from current regex; extended to other attrs |
| Conditional show | `th:if="${paymentsEnabled}"` | `<Show when="paymentsEnabled">...` | emit `__TH_IF__paymentsEnabled__TH_END__` wrappers |
| Conditional hide | `th:unless="${paymentsEnabled}"` | `<Hide when="paymentsEnabled">...` | emit `__TH_UNLESS__paymentsEnabled__TH_END__` wrappers |
| Iteration | `th:each="x : ${xs}"` | `<Each items="xs" as="x">...` | emit `__TH_EACH__x__xs__TH_END__` wrappers |

**`th:style`** does NOT need a dedicated sentinel position. Audit
found exactly one use, at `daily-summary.mjml:75`:

```html
<div th:each="b, bStat : ${bookings}"
     th:style="${bStat.last} ? 'padding: 6px 0;'
                             : 'padding: 6px 0; border-bottom: 1px solid #E8DFF5;'">
```

This is an iteration-conditional pick between two fixed style strings,
not a generic dynamic-property bridge. The react-email translation
uses native JSX style objects driven by the iteration metadata exposed
by `<Each>`:

```tsx
<Each items="bookings" as="b" indexAs="bStat">
  <div style={{
    padding: '6px 0',
    borderBottom: bStat.last ? 'none' : '1px solid #E8DFF5',
  }}>
```

No sentinel needed — the conditional resolves at iteration time inside
JSX. If a future template needs a generic `th:style` bridge, add the
7th position then; the current six suffice.

Sentinel format: HTML-comment for text-node positions (React cannot
emit accidentally), underscore-bracketed for non-text positions
(HTML comments illegal inside attributes / styles). Build fails if any
`__TH_` or `<!--TH:` literal survives post-process.

## Image strategy

**Decision: ADR Option A (recommended in baseline doc)**: extend the
Header component to emit BOTH a CID-attached brand logo AND a hosted
fallback. Keep the existing `qleex.com/email-assets/` subpath; do NOT
stand up `static.qleex.com` for this migration. Hosted-image domain
work is a separate infra plan.

Rationale:
- Yandex Mail web + Mail.ru default to "images blocked for new senders."
  CID attachment renders even when blocked; hosted does not.
- Today we ship a single logo image. The visual change is small.
- Phase 1 GATE validates with images-off toggle: CID must render, hosted
  alt text must show.

Hero / portfolio images (none today, but possible in marketing future)
stay hosted because CID-attaching multi-MB hero images breaks the
10 MB email cap.

### CID wiring prerequisite (NOT a small change)

Verified in Phase 0 audit: today `PostboxRawMessageBuilder` builds
`multipart/mixed` for attachment paths and `EmailAttachment` has no
`contentId` field. CID image references require `multipart/related`
with `Content-ID` headers on each inline part. Without wiring,
`<img src="cid:logo@qleex">` resolves to a broken icon in every client.

Phase 1 must complete the following BEFORE the GATE test (these are
implementation tasks, not Phase 2 work):

1. **`EmailAttachment.kt`**: add `contentId: String?` field (null for
   regular attachments; non-null marks the part as a CID-referencable
   inline image).
2. **`PostboxRawMessageBuilder.kt`**: detect when any attachment has a
   non-null `contentId`. Switch the outer MIME structure from
   `multipart/mixed` to `multipart/related` containing
   `multipart/alternative { text/plain; text/html }` + each inline-CID
   `image/*` part. Set `Content-ID: <${attachment.contentId}>` and
   `Content-Disposition: inline; filename="..."` on each CID part.
3. **`PostboxRawMessageBuilderTest.kt`**: regression test asserting
   the MIME structure when a CID attachment is present, including the
   `Content-ID` header byte-presence and the `multipart/related` outer
   wrapper.
4. **`Header.tsx` (Phase 2)**: emits `<img src="cid:qleex-logo" />`
   when `Header` is rendered with `kind="cid"`, with the parent send
   path attaching `EmailAttachment(filename="qleex-logo.png",
   bytes=brandLogoBytes, contentId="qleex-logo", ...)`.
5. **Brand logo bytes**: load once at startup (e.g., a
   `@PostConstruct` bean reading the classpath resource at
   `src/main/resources/static/email-assets/qleex-logo-violet.png`)
   and inject as an attached part on every send that uses the Header
   component.

Risk: this is ~half a day of Spring + MIME work that the v4 plan
hand-waved. If it slips, the CID-fallback ships in a follow-up commit
within Phase 2; the Phase 1 GATE then validates hosted-only rendering
with images-blocked on the pilot pair, accepting that broken-icon
display is the current MJML behaviour too (parity preserved). Document
in the Phase 1 GATE report whether CID landed in-Phase or deferred.

Alternative if CID wiring proves too risky for Phase 1 timing: defer
CID to a separate post-migration follow-up, accept current "hosted
only, broken icon in Yandex Mail with images blocked" behaviour as
the migration baseline (it matches today's MJML behaviour), and let
the migration ship without changing the image strategy.

## Font fallback stacks

Single source of truth in `_lib/tokens.ts`:

```ts
export const fonts = {
  body: 'Inter, "Helvetica Neue", Helvetica, Arial, sans-serif',
  serif: 'Lora, Georgia, "Times New Roman", serif',
  // MSO override for Outlook 2019/2021 Windows: forces Arial
  // because Calibri has weak Cyrillic kerning.
  msoOverride: 'Arial',
};
```

Cyrillic-glyph coverage verified across the chain: Inter has full
Cyrillic; Helvetica Neue varies by OS; Arial has solid Cyrillic
on every platform we target.

## npm registry decision

Defer to a separate plan. This migration accepts public npm as a
dependency surface. The existing MJML chain has the same dependency;
the migration doesn't worsen sanctions exposure. Verdaccio / Yandex
Cloud Artifact Registry stand-up belongs in `infra-plan.md`.

## Phase 5 destination shape

NEW repo `qleex-git/email-components`. Package name
`@qleex/email-components`. Distribution via `npm install git+ssh://...#<sha>`
SHA-pin (NOT npm public registry, NOT GH Packages alone). Vendored
`vendor/email-components/` fallback in each consumer repo for emergency
build. Phase 5 lives in its own plan section; minimum-viable initial
integration is `tokens.ts` only (cheap, high payoff).

## Audit-event additions

**Correction vs draft**: do NOT add `EMAIL_ENGINE_FLIPPED` to
`DomainEventType`. The repo's convention (see ADR 0011 §A vs §B
discussion) is that `DomainEventType` is the **outbox-event** taxonomy
— rows in it trigger handler invocations. Engine flips are
audit-only, never outbox-routed. Adding them would force every
`DomainEventType.values()` consumer to handle a value with no handler.

Project pattern verified across 15+ call sites: audit actions are
passed as inline string literals to `AuditService.log(action: String, ...)`.
Examples: `"EARNINGS_EXPORT"`, `"AUTOPAY_ATTEMPTED"`,
`"TRUSTED_DEVICE_ADDED"`, `"CARD_ACTIVATED"`. No central enum.

Migration uses the same pattern. For searchability, the action
constants live on `EmailEngineFlag.Companion`:

```kotlin
companion object {
  const val ACTION_ENGINE_FLIPPED = "EMAIL_ENGINE_FLIPPED"
  const val ACTION_TEMPLATE_OVERRIDE_CHANGED = "EMAIL_TEMPLATE_OVERRIDE_CHANGED"
}
```

Emission via `AuditService.log(...)` with `metadata` carrying the
diff as JSON:

```kotlin
auditService.log(
  action = EmailEngineFlag.ACTION_ENGINE_FLIPPED,
  actorId = operatorUserId,
  entityType = "email_template_engine",
  entityId = templateName ?: "*",
  metadata = """{"old":"MJML","new":"REACT_EMAIL"}""",
)
```

`audit_events.action` is free-form TEXT (no CHECK constraint per
`V1__init.sql:5`) so no Flyway migration is needed. V25 audit hash
chain integrity is preserved (existing append path).

**Phase 0 scope**: only the action constants land. Actual emission
wiring (at config refresh / admin endpoint flip) lands in the Phase 3
cutover commit. Until then the flag is read-only and operator-driven
via env vars + redeploy.

## Off-ramp

If the Phase 1 GATE on Outlook 2019 Windows OR Yandex Mail web/iOS
reveals unacceptable parity drift on either pilot pair (`otp-login`,
`booking-confirmed`, `reminder-1h`):

1. **Stop**. Do NOT proceed to Phase 2.
2. Dismiss both Dependabot alerts via GitHub UI with reason `not_used`
   and dismissal note:
   > Build-time only; `minify: false`; controlled MJML inputs. CVE
   > code paths not reachable in production. Documented in
   > `docs/adr/0012-react-email-migration.md` §Off-ramp.
3. Update this ADR's `Status:` to `Superseded (Phase 1 GATE failure)`.
4. Document failure mode in `docs/email-migration-baseline.md` so any
   future attempt has the regression data.
5. Reclaim §11.5 Phase D timeline. Migration deferred to post-launch.

The Phase 0 baseline freeze, audit findings, soak telemetry panel, and
npm-proxy plan remain useful artefacts regardless of the off-ramp.

## Consequences

### Positive
- Marketing-template volume migrates BEFORE Phase G scale-up.
- Brand-token source-of-truth between web and email after Phase 5.
- Active-maintenance engine on the email path.
- Dependabot alerts closed as a side effect.

### Negative
- 22-25 days of focused engineering effort.
- Coordination with §11.5 Phase D timing (Phases 0-1 must complete
  before Phase D begins).
- 14-day prod soak window before MJML retirement.
- Phase 1 GATE has a ~30% probability of triggering off-ramp based on
  reviewer's flagged Outlook MSO risk. If off-ramp triggers, ~5 days
  of Phase 0 + Phase 1 sunk into a baseline freeze + audit that has
  long-term value but doesn't ship the migration.

### Neutral
- Per-template engine override adds an operational surface (one more
  config to know about). Removed at Phase 4 retirement + 30-day cooldown.

## Related

- Migration plan: `docs/plans/react-email-migration.md`.
- Baseline freeze + audit findings: `docs/email-migration-baseline.md`.
- Email-templating contract (preserved unchanged):
  `~/.claude/rules/common/email-templating.md`.
- §11.5 campaigns rollout (the volume driver):
  `docs/runbooks/email-campaigns-flag-on-progress.md`.
- Companion ADR 0011 (marketing consent gate, semantically adjacent).
