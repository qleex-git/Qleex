# Plan v3: MJML → react-email migration (Qleex backend + qleex-web)

> **Permanent location**: this plan will be committed to
> `docs/plans/react-email-migration.md` after approval.
>
> **Status**: DRAFT v3 for approval. Not started.
>
> **Execution model**: batched. After approval we save the plan file,
> then execute one batch at a time, each batch closed by a separate
> commit + verification step before starting the next. Phase 0 + Phase 1
> approved to begin; Phase 2+ blocked on closing Phase 1 GATE
> guardrails.
>
> **Adapted for**: RU market 2026, Yandex Postbox + Yandex Mail / Mail.ru
> as P0 clients, small team (one engineer + Claude pair-review),
> sanctions-aware tooling, our V25 audit hash chain, our
> `PaymentsFeatureFlag.require()` pattern.

---

## Context — why we're doing this

The two Dependabot CVEs (`mjml@4.15.3` mj-include path traversal,
`html-minifier@4.0.0` ReDoS) are **not exploitable** in our setup —
build-time only, controlled inputs we author ourselves, html-minifier's
code path is cold (`minify: false`). CVE silencing alone does NOT justify
a pre-launch 6-phase migration.

**The real pre-launch driver**: marketing campaigns are about to become
the largest email volume source. §11.5 code is on master, flag-on queued,
Phase G scales from 5 internal recipients → 10 000 per campaign. Every
campaign template shipped on MJML is one we must (a) migrate later
against a live prod base, or (b) keep on an unmaintained engine
indefinitely. The cost curve favours migrating before marketing volume
ramps.

Secondary drivers (real but not sufficient alone):
- **Shared component library with qleex-web** — today we hand-translate
  brand tokens (violet `#7C3AED`, gold `#D4AF37`, Inter/Lora) across
  Next.js design system + MJML emails. One change = three PRs. Post
  Phase 5: one PR.
- **DX after migration** — TSX components vs MJML XML soup.
- **CVE cleanup as side effect**, not primary case.

Explicit off-ramp: if Phase 1 GATE (Outlook + Yandex Mail parity)
fails, dismiss CVEs with `not_used` reason citing "build-time only,
minify: false, controlled inputs", keep MJML, defer to post-launch.
Phase 0 baseline + audit + soak telemetry + npm-proxy decisions remain
usable artefacts regardless.

User decisions (locked in 2026-05-17):
- **Timing**: pre-launch. Phase 0 + Phase 1 GATE before §11.5 Phase D.
- **Scope**: include qleex-web shared library as Phase 5 (post Phase 4).
- **Compiled HTML stays committed** for PR-reviewable audit trail.

---

## Verified code state — actual reality (audited 2026-05-18)

A code audit was done before plan finalisation to verify what already
exists, what doesn't, and what assumptions in the plan are wrong. The
plan downstream uses these verified facts, not assumptions.

### Already exists (good news — less Phase 0 scaffolding needed)

- **34 top-level MJML templates** + 3 partials confirmed. All have
  matching `.html` and hand-written `.txt` companions. No orphans.
- **`EmailHtmlSnapshotTest`** exists at
  `src/test/kotlin/com/qleex/notifications/content/EmailHtmlSnapshotTest.kt`
  with 68 golden snapshots under `src/test/resources/email-snapshots/`
  (34 templates × 2 locales). Deterministic seed via fixed `deliveryId`
  + `unsubscribeUrl` + `EmailPreviewFixtures.seedModel()`. **Baseline
  freeze re-uses this directory, NOT a new `email-baseline/`.**
- **`EmailTemplateRendererTest`** exists. Parametrised over
  `template × locale` (locale = RU + EN). Role variation is NOT in the
  matrix today; it's `CLIENT` only. Plan must NOT claim role variation
  exists.
- **`EmailAccessibilityTest`** ALREADY EXISTS at
  `src/test/kotlin/com/qleex/notifications/content/EmailAccessibilityTest.kt`.
  WCAG-AA smoke: `<html lang>`, every `<img>` has alt, heading order
  monotonic, every `<a>` has text or `aria-label`. **Do NOT recreate
  as "NEW" in any phase.**
- **`EmailHtmlSnapshotTest` is the regression-baseline contract.**
  Add a `MjmlVsReactEmailSemanticDiffTest` only as an additional layer
  during migration; the existing snapshot test already enforces
  byte-equivalence per template.
- **`email.render.error{template, reason}` counter already exists** in
  `LifecycleEmailService` (and likely other callers). Plan must
  EXTEND this counter with `engine` and `locale` tags, not introduce
  a parallel `email.render.error` counter.
- **`<mj-preview>` preheader already wired** in MJML templates via
  `<mj-preview>[[${previewText}]]</mj-preview>` populated from
  `ctx.setVariable("previewText", previewText)`. Translate to a
  `<Preheader>` react-email component that emits the equivalent
  hidden-div.

### Confirmed plan assumptions (no change)

- **Subject path is `MessageSource.getMessage("$template.subject", null, locale)`**
  at `EmailTemplateRenderer.kt:61`. Engine-independent. Never traverses
  React render. Good.
- **`EmailTemplateRenderer.render(...)` does no structural body parsing.**
  Lines 44-107. It renders via Thymeleaf and passes through. Engine
  swap is safe.
- **`REQUIRED_HEADERS` constant** at `EmailTemplateRenderer.kt:200-209`.
  Eight keys verbatim: `List-Unsubscribe`, `List-Unsubscribe-Post`,
  `Auto-Submitted`, `X-Auto-Response-Suppress`, `Precedence`,
  `Message-ID`, `X-Qleex-Template`, `X-Qleex-Locale`.
- **80 KB cap** enforced at `scripts/build-email-templates.js:146` via
  `GMAIL_BUILD_WARN_BYTES = 80 * 1024`, checked in `checkSize()` 152-165.
- **UTF-8 no BOM** already correct: `fs.writeFileSync(outPath, html, 'utf8')`
  at line 240. Plan's BOM-check is a verification gate, not a new
  requirement.
- **Node 20.18.0 pinned** via gradle-node-plugin in `build.gradle.kts`.
- **No template path hardcoding outside `EmailTemplateRenderer`** —
  grep clean for `templates/email/` literal in Kotlin/Java code.

### Plan assumptions THAT WERE WRONG — corrections

| Assumption in earlier plan draft | Reality | Plan correction |
|---|---|---|
| RU is default (`email.properties`); EN suffix (`email_en.properties`) | **EN is default (`email.properties`); RU suffix (`email_ru.properties`)** | All file references updated; Phase 0.1 catalogue includes RU keys |
| i18n properties at `src/main/resources/email.properties` | Actual location: **`src/main/resources/messages/email/`** subdirectory | All references updated |
| `EmailHtmlSnapshotTest` may not exist; create new | Exists with 68 golden snapshots | Reuse; do NOT create parallel `email-baseline/` |
| `EmailAccessibilityTest` is NEW Phase 3 | **Already exists** | Drop from "NEW" lists; extend matrix if needed |
| `EmailSubjectI18nTest` is NEW Phase 0 | Subject coverage already in `EmailTemplateRendererTest:108-119` | Drop as separate; extend existing test if missing assertions |
| New metric `email.render.error{template, reason, engine, locale}` | Existing `email.render.error{template,reason}` | Extend existing with `locale + engine` tags; don't fork dashboards |
| `audit_events.action` has CHECK constraint requiring migration | No CHECK constraint; column is free-form TEXT (`V1__init.sql:5`) | Drop "V-NN__add_email_engine_audit_actions.sql"; just add enum value |
| `AuditService.append(...)` | Actual method is `AuditService.log(action, actorId, entityType, entityId, metadata, ipAddress, userAgent, reason, requestId)` | All call sites use `.log(...)` |
| Image strategy is currently CID or undefined | **Single hosted URL** `https://qleex.com/email-assets/qleex-logo-violet.png` in `_partials/header.mjml:8-15`. No CID anywhere | ADR decides whether to ADD CID (recommended for brand-critical) OR keep hosted. `static.qleex.com` does not exist; image-host is `qleex.com/email-assets/` subpath |
| Preheader needs new `<Preheader>` test | `<mj-preview>` already populates hidden div; just translate to a `<Preheader>` react-email component | Drop `EmailPreheaderTest` as new; extend snapshot test to assert preheader DOM presence |
| Thymeleaf cache config per profile YAML | Cache set in `EmailTemplateConfig.kt:49-52` via `resolver.isCacheable = true`. Spring Boot default `spring.thymeleaf.cache` (true in prod, false in local/test) | Cutover runbook documents cache-bust by referencing `EmailTemplateConfig` |
| `build-email-templates.js` post-process handles 6 positions | Current post-process is THIN: only `/href="THYMELEAF:([A-Za-z][A-Za-z0-9_]*)"/g` regex on href attribute (lines 77-84) with fail-safe at 92-99 | Plan's 6-position bridge is correct EXTENSION; current covers position 2 (attribute) only |
| RU is the primary i18n with EN fallback | The codebase has EN as default with RU explicit suffix | Doesn't change rendering (locale negotiation works either way) but does flip how new keys are added |

### Does not exist (legitimate NEW work)

- `MjmlVsReactEmailSemanticDiffTest` — NEW Phase 0; deletes Phase 4.
- `FiscalReceiptStructureTest` — NEW Wave 3.5.
- `EmailHeadDarkModeTest` — NEW Phase 2.
- `OutlookButtonHasVmlFallbackTest` — NEW Phase 2 (replaces vague
  `OutlookMsoConditionalTest`).
- `EmailEngineProperties` + `EmailEngineFlag` — NEW Phase 0.
- `EMAIL_ENGINE_FLIPPED` enum value in `DomainEventType` — NEW Phase 0
  (Kotlin enum addition only; no Flyway migration).
- `static.qleex.com` infrastructure — only NEW if ADR decides to move
  image hosting off `qleex.com` subpath.
- `<Preheader>` react-email component — NEW Phase 2.
- `<I18n>` + `<I18nArgs>` react-email components — NEW Phase 1.
- `_lib/thymeleaf-bridge.ts` 6-position contract — NEW Phase 1 (extends
  current thin regex).
- Yandex Postbox HTML-constraint documentation — NEW Phase 0 (no current
  doc covers `<a>` requirements, link-rewriting, `<style>`-block
  handling).
- DKIM-aligned reverse DNS doc for image-host domain — NEW Phase 0
  if ADR keeps hosted strategy.
- `email-migration-soak-status` Grafana panel — NEW Phase 0.
- `verify-email-build-deterministic` CI job — NEW Phase 0.

---

## Architecture — Pattern A with engine flag + parallel pipelines + audit-chain trail

```
src/main/resources/email-src/        ← MJML sources (UNCHANGED through Phase 3)
src/main/resources/email-src-rx/     ← NEW react-email TSX sources

scripts/build-email-templates.js     ← EXTENDED (not rewritten) — file-extension gate
  ├─ .mjml → existing pipeline → templates/email/<name>.html       (unchanged)
  └─ .tsx  → react-email render → templates/email-rx/<name>.html   (new)
  Both branches share: Thymeleaf-bridge post-process, juice (conditional),
  html-validate, 80 KB size cap, .txt sibling check, UTF-8-no-BOM,
  byte-deterministic output

EmailTemplateRenderer.kt             ← reads EmailEngineFlag.resolve(template)
                                     ├─ MJML → templates/email/<name>.html
                                     └─ REACT_EMAIL → templates/email-rx/<name>.html
                                     + render exceptions → email.render.error{template, reason, engine, locale}
                                     + every engine flip → audit event EMAIL_ENGINE_FLIPPED (V25 chain)
```

Architecture invariants:
- Three template-engine-independent layers (consent, HMAC, 8 headers)
  remain in `EmailDeliveryService`, `PostboxWebhookController`,
  `OutgoingEmail.requireCompleteHeaders()`.
- Subject + preheader rendered via Spring `MessageSource.getMessage(key, args, locale)` —
  **never** through React render. Audited in Phase 0.
- Audit events on every engine config change (V25 hash-chained,
  matches our existing pattern in `AuditService`).

Rejected alternatives (recorded in ADR):
- Pattern B (Node sidecar at runtime): JVM-only deploy lost.
- Pattern C (GraalVM JS): React tree unreliable on JVM JS engines.
- Stay-on-MJML + dismiss CVEs: Phase 1 GATE off-ramp.

---

## Non-negotiable invariants (preserved)

1. Analytics consent gates Open/Click — at `EmailDeliveryService`.
2. Webhook HMAC + 5-min replay + 7-day dedup — at `PostboxWebhookController`.
3. Eight compliance headers, every send — `EmailTemplateRenderer.REQUIRED_HEADERS`
   + `OutgoingEmail.requireCompleteHeaders()`.
4. i18n RU + EN both required — missing key throws at render time.
5. Plain-text companions hand-written — `<name>.txt` not generated.
6. No `th:utext` in any migrated template — build-time CI grep check.
7. OTP/security hardcodes `TRANSACTIONAL_UNTRACKED` —
   `OtpEmailService` / `LifecycleEmailService` unchanged.
8. **New**: Build is byte-deterministic (build twice → empty diff).
9. **New**: No sentinel literals leak past post-process
   (`__TH_*__` and `<!--TH:*-->` patterns banned in final output).
10. **New**: 152-ФЗ purpose-disclosure footer on every category
    (already auto-injected; CI test enforces it stays).
11. **New**: 54-ФЗ fiscal block structure (receipts) preserved per
    `FiscalReceiptStructureTest`.

---

## Top-tier RU 2026 baseline (what top Russian companies do)

Quick reference for the design choices in this plan, derived from public
patterns at Yandex, Sber, Tinkoff, Avito, VK:

| Practice | Why for RU 2026 | Plan position |
|---|---|---|
| Self-hosted npm proxy (Verdaccio / Yandex Artifact Registry) | Sanctions resilience; npm public has had RU IP-block incidents 2024-25 | Phase 0 ADR decides defer-vs-setup; acknowledge as risk |
| CID-attached brand-critical images | Yandex Mail / Mail.ru block externals by default | Phase 0 ADR decides image strategy |
| Cyrillic font fallback stacks | Outlook 2019 + Yandex Mail use defaults; Cyrillic kerning weak in Calibri | `tokens.ts` enumerates stacks |
| Yandex Mail + Mail.ru as P0 test matrix | RU primary clients | Phase 1 GATE matrix |
| RU plural rules (4-form) in i18n | "1 час", "2 часа", "5 часов" — most user-visible quality lever | `<I18n args={...}>` extended |
| 152-ФЗ purpose-of-processing footer | Regulatory requirement | Already enforced; CI keeps it |
| 54-ФЗ fiscal-data structure | Regulatory requirement | `FiscalReceiptStructureTest` |
| Per-template audit log of config changes | Investigation hygiene | V25 chain emits `EMAIL_ENGINE_FLIPPED` |
| Two-operator approval for marketing template changes | §11.5 already enforces | `campaign-body` re-approval after migration |
| Synthetic monitoring per template | Render-failure detection ahead of bounce signal | Daily synthetic-send per template |
| Multi-stage soak (canary → staged → full) | Standard top-tier RU rollout pattern | 72h staging + 7d prod canary + 14d before Phase 4 |
| DKIM-aligned reverse DNS for image-hosting domain | Some RU clients downgrade cross-domain image trust | `static.qleex.com` provisioning if hosted images chosen |
| Self-hosted CI runner (Yandex Cloud) | GitHub-hosted runner sanction risk | Acknowledged as future project, out of this migration's scope |

What we explicitly DO NOT do (cost > value for RU 2026):
- AMP for Email (Yandex Mail / Mail.ru don't meaningfully support).
- BIMI VMC (Yandex / Mail.ru don't enforce in 2026).
- Litmus / Email on Acid (US-billed; sanctions friction).
- Puppeteer visual regression (low signal at email-client zoo coverage).

---

## Phase 0 — Audit, baseline freeze, ADR, scaffolding (3 days)

### 0.1 — Pre-flight verification (Claude Code, no edits)

Most of this is already done — see "Verified code state" section above.
Phase 0.1 remaining tasks are the gaps that audit could not cover:

- **Catalogue plural patterns** in
  `src/main/resources/messages/email/email.properties` (EN default) +
  `email_ru.properties` (RU). Grep for ICU `{0,plural,...}` and
  Thymeleaf `#{key(arg)}` patterns. Estimate exposure (likely 5-10
  keys in reminders + booking + recurring). Identifies which templates
  Wave 3.3 (reminders) MUST exercise plural path.
- **Catalogue date/number format strings**: grep MJML sources for
  `${#temporals.format(...)}` + `${#numbers.format(...)}` + locale
  parameters.
- **Image inventory** is partial: only one `<mj-image>` found at
  `_partials/header.mjml:8-15` (hosted logo). Verify no other images
  embedded via base64, CID, or `<img>` directly in any template.
- `ls docs/adr/` to confirm next ADR number (likely 0012; verify).
- **Yandex Postbox HTML constraints**: research not yet done. Phase 0.1
  task: read Postbox API documentation in YC docs + Postbox dashboard;
  document `<a>` link-rewriting attribute requirements, max HTML size
  beyond 80 KB, `<style>` block handling. Findings recorded in ADR.
- Confirm exact wall-clock baseline by running
  `./gradlew compileEmailTemplates` twice (cold + warm) and recording
  per-template render time + heap peak. Establishes the ≤1.5× regression
  budget.

### 0.2 — Baseline freeze (reuses existing snapshots)

The existing `EmailHtmlSnapshotTest` already snapshots all 34 templates
× 2 locales to `src/test/resources/email-snapshots/` (68 files). These
ARE the regression baseline — no new `email-baseline/` directory needed.

- `git checkout -b prep/react-email-migration`.
- Run `./gradlew test --tests EmailHtmlSnapshotTest` to confirm
  current snapshots are deterministic.
- Verify snapshots are committed and up-to-date (no `__updated__`
  drift artefacts).
- **PII grep on snapshot files** before treating as baseline contract:
  grep for `+7\d{10}`, real email patterns (`[^@\s]+@[^@\s]+\.[a-z]+`
  excluding `qleex.com` / `example.com`), 16-digit card patterns,
  UUID regex (excluding fixture seeds). Add `verify-email-snapshots-no-pii`
  CI job that runs this grep on every PR touching `email-snapshots/`.
  Expected clean: `EmailPreviewFixtures` uses masked phones
  (`+7 (***) 123-45-67`) + fake names (`Анна Тестова`) + safe domains.

### 0.3 — ADR `docs/adr/0012-react-email-migration.md`

Mandatory content:

- Decision + three rejected alternatives.
- Pre-launch justification (marketing-volume curve, NOT CVEs alone).
- **Image strategy decision**:
  - CID-attached: logo, brand mark, any always-visible icon < 50 KB.
  - Hosted: hero images, portfolio photos > 50 KB.
  - Hosting domain: `static.qleex.com` (Phase 0 stand-up if not yet
    live; DKIM-aligned reverse DNS verified via `dig`).
  - Alt text mandatory on every `<img>`.
- **Font fallback stacks** in `tokens.ts`:
  - `body: 'Inter, "Helvetica Neue", Helvetica, Arial, sans-serif'`
  - `serif: 'Lora, Georgia, "Times New Roman", serif'`
  - Outlook MSO override: `mso-font-family: Arial`.
- **npm proxy direction**: Phase 0 chooses between:
  - **Option A** (defer): use public npm; pin all deps in lockfile;
    add flag to ADR risk register. Acceptable for this migration since
    we already depend on public npm for the existing MJML chain.
  - **Option B** (concurrent): stand up Verdaccio on the prod VM with
    cache-and-pin semantics; CI uses `--registry` flag. Adds 1-2 days.
  - Default recommendation: **Option A** for this migration; capture
    Option B as a separate plan in `infra-plan.md`.
- **Plural-args bridge design**:
  - `<I18n k="email.reminder.body" args={{ hours: TH.text('hoursUntil') }} />`
  - Post-process → `<span th:text="#{email.reminder.body(${hoursUntil})}"></span>`.
  - Thymeleaf's `MessageFormat` handles RU 4-form plurals via `{0,plural,...}`
    if keys use ICU syntax (verify in 0.1 catalogue).
- **Phase 5 destination shape**: components live in Qleex repo through
  Phase 4; Phase 5 extracts to NEW repo `qleex-git/email-components`
  consumed via `npm install git+ssh://...#<sha>` SHA-pin (NOT
  registry runtime dep). Vendored fallback documented.
- **Image strategy decision** — current state verified:
  - Single hosted logo at `https://qleex.com/email-assets/qleex-logo-violet.png`
    (no CID anywhere, no `static.qleex.com` infrastructure).
  - ADR options: (a) Keep `qleex.com/email-assets/` subpath (lowest
    change); add CID alongside for brand-critical (logo) so Yandex
    Mail / Mail.ru users with images-off still see brand. (b) Stand up
    `static.qleex.com` with DKIM-aligned reverse DNS (more work but
    matches top-tier RU practice).
  - **Recommended**: Option A — extend `_partials/header.mjml` (and
    future react-email `Header.tsx`) to use BOTH CID logo and hosted
    fallback. Cheap; high payoff in Yandex Mail rendering.
  - Phase 1 GATE empirically validates with images-off toggle.
- **Audit-event additions**: `EMAIL_ENGINE_FLIPPED` +
  `EMAIL_TEMPLATE_OVERRIDE_CHANGED` enum values added to
  `DomainEventType.kt` (Kotlin enum addition only — `audit_events.action`
  is free-form TEXT, no Flyway migration needed; verified `V1__init.sql:5`).
- **`AuditService.log(...)` signature** (verified): 9 fields
  `(action, actorId, entityType, entityId, metadata, ipAddress,
  userAgent, reason, requestId)`. Engine-flip emission uses `metadata`
  for the `old → new` diff JSON.
- **Render-failure metric extension** (verified): existing
  `email.render.error{template, reason}` counter in `LifecycleEmailService`
  callers. Plan EXTENDS this with `engine` + `locale` tags rather than
  introducing a new counter — preserves existing dashboards + alerts.
- **Off-ramp**: Phase 1 GATE Outlook/Yandex parity fail → dismiss CVEs
  (`not_used` reason text in ADR), keep MJML, defer post-launch.
- **`EmailTemplateRenderer.kt` body-parse contract** (verified): the
  renderer does NO structural parsing — `render(...)` at lines 44-107
  just passes through Thymeleaf-rendered output. Engine swap is safe.

### 0.4 — Config flag scaffolding + metric extension

- `EmailEngineProperties` class (NEW):
  - `engine: EmailEngine` (enum `MJML` | `REACT_EMAIL`, default `MJML`).
  - `engineByTemplate: Map<String, EmailEngine>` (per-template override).
  - **Boot-time validator**: both directories exist; gauge
    `email.templates.loaded{engine}` matches expected count; map keys
    validate against `EmailPreviewFixtures.ALL_TEMPLATES`.
- `EmailEngineFlag` companion (NEW; mirrors `PaymentsFeatureFlag.require()`
  pattern):
  - `EmailEngineFlag.resolve(templateName): EmailEngine`
  - Single source of truth read by `EmailTemplateRenderer` + audit
    emitter.
- **Extend existing render-failure metric** (verified existing in
  `LifecycleEmailService`): add `engine` + `locale` tags to the existing
  `email.render.error{template, reason}` counter. New full tag set:
  `email.render.error{template, reason, engine, locale}`. Existing
  dashboards + alerts continue to work; new dashboards filter on the
  new tags. Touch every existing call site (small, ~3-5 callers).
- **Audit emission** (uses existing `AuditService.log(...)`): every
  config refresh that changes engine or override map emits an audit
  event via:
  ```kotlin
  auditService.log(
    action = DomainEventType.EMAIL_ENGINE_FLIPPED.name,
    actorId = currentUserId,
    entityType = "email_template_engine",
    entityId = templateName ?: "*",
    metadata = """{"old":"MJML","new":"REACT_EMAIL"}""",
    ...
  )
  ```
  Add `EMAIL_ENGINE_FLIPPED` + `EMAIL_TEMPLATE_OVERRIDE_CHANGED` values
  to `DomainEventType` Kotlin enum. **No Flyway migration** —
  `audit_events.action` is free-form TEXT per `V1__init.sql:5`.
- New metrics:
  - `email.send.engine{engine,template}` counter.
  - `email.templates.loaded{engine}` gauge.
  - (Optional, dual-mode) `email.engine.parity.divergence{template}`
    counter.

### 0.5 — Test scaffolds (no react-email yet)

- `MjmlVsReactEmailSemanticDiffTest.kt` (NEW) — parametrised over
  (template × locale). Loads the existing
  `src/test/resources/email-snapshots/<name>__<locale>.html` (frozen
  MJML output, already committed) + `src/main/resources/templates/email-rx/<name>.html`
  (react-email, initially absent → SKIPPED, not FAILED). jsoup-normalised
  DOM comparison: drop whitespace, sort attributes, collapse entities,
  ignore Thymeleaf-bridge artefacts (`th:*`, sentinel-shaped strings).
  Self-deletes in Phase 4.
- **`EmailTemplateRendererTest` extension** (existing — extend):
  - Existing assertions stay (8 headers, subject non-blank, preview
    non-blank, plain-text-no-tags, Message-ID deterministic).
  - Add: subject contains no `__TH_`, `<!--TH:`, `THYMELEAF:`, or
    `??` substrings (was going to be `EmailSubjectI18nTest`; merge in
    to avoid test sprawl).
  - Add: preheader DOM element exists in rendered HTML and is hidden
    (was going to be `EmailPreheaderTest`; merge in).
- `EmailHtmlSnapshotTest` (existing — reuse):
  - During Phases 1-3, each migrated template re-snapshots its
    react-email output. PR diff shows snapshot delta.
  - Phase 4 retires MJML snapshots; only react-email survives.
- **`verify-email-build-deterministic`** CI job (NEW, not JUnit): run
  `./gradlew compileEmailTemplates` twice in clean checkout, `diff -r
  templates/email/ templates/email-rx-second-run/`. Must be empty.
  **Pre-gate: this CI job must pass on three consecutive PRs against
  current MJML output BEFORE Phase 1 GATE is considered valid.**

### 0.6 — Soak-telemetry dashboard

- Grafana panel `email-migration-soak-status`:
  - 4 conditions × 14 days = heatmap.
  - Green only when all four hold: zero per-template `MJML` override
    active for templates that should be on `REACT_EMAIL`; zero
    `email.render.error` over 24h window; per-template bounce-rate
    delta ≤ +1pp vs pre-migration baseline; zero `email-render-regression`
    GitHub issues open.
- Single endpoint `/api/v1/internal/email-migration-status` returns
  JSON with these 4 conditions for automation.
- Phase 4 PR description must paste a screenshot showing 14 green days.

### 0.7 — CI gate jobs (initially against MJML; carry forward to migration)

- `verify-email-build-deterministic` (run twice → diff).
- `verify-email-no-utext` (grep `th:utext` in `templates/email*/*.html`).
- `verify-email-size-cap-80kb` (largest compiled HTML ≤ 80 KB).
- `verify-email-snapshots-no-pii` (one-shot on Phase 0 baseline commit).
- `verify-email-subject-no-sentinel` (post-rendering on a representative
  subset; full coverage via extended `EmailTemplateRendererTest` in JUnit).

**Phase 0 deliverable**: ADR merged + baseline committed + scaffolding
landed + 3 consecutive green `verify-email-build-deterministic` runs +
soak panel live. Zero user-facing behaviour change.

---

## Phase 1 — Build pipeline + Thymeleaf-bridge + 3-template pilot (4 days)

### 1.1 — Build script extension (not rewrite)

- Extend `scripts/build-email-templates.js` with file-extension gate:
  - `.mjml` → existing pipeline (untouched).
  - `.tsx` → new react-email branch.
- Both share post-process: Thymeleaf-bridge → juice (conditional, see
  1.1.bis) → html-validate → 80 KB cap → .txt sibling → **UTF-8-no-BOM
  enforcement** (`{ encoding: 'utf8' }`, assert no `0xEF 0xBB 0xBF`).
- React-email render call:
  `@react-email/render(<Component {...placeholders} />, { pretty: false, plainText: false })`.

### 1.1.bis — Juice empirical decision

Phase 1 acceptance includes: with-juice vs no-juice variants on both
pilot templates rendered in Yandex Mail + Outlook + Gmail. Pick the
variant that renders correctly in all three; if both work, drop juice
(simpler dep tree). Document the choice + evidence in ADR.

### 1.1.ter — React determinism CI gate

Before pilot template merges:
- `verify-email-build-deterministic` job runs against the new pipeline
  (with both pilot templates landed).
- Must produce identical output across two CI runs.
- If non-deterministic (suspected `useId`, hydration markers): pin
  React `useId` via `IDPrefix` provider or set `__NEXT_USE_ID_PREFIX`
  env var; ensure no random / Date.now() calls in components.
- Block Phase 1 GATE until determinism gate green.

### 1.2 — Thymeleaf-bridge contract (revised)

Six placement positions enumerated. Sentinel choice is **position-specific**:
HTML text uses an HTML comment (React cannot emit accidentally and
post-process regex is unambiguous); attribute / style / URL / CSS / MSO
positions use underscore-bracketed sentinels (HTML comments illegal
inside attributes).

```typescript
// src/main/resources/email-src-rx/_lib/thymeleaf-bridge.ts

export const TH = {
  // 1. HTML text node (HTML-comment sentinel — React cannot emit
  //    accidentally; post-process regex is unambiguous):
  //    <span><TH text k="userName"/></span>
  //    Post-process: <span th:text="${userName}"></span>
  text: (k: string) =>
    `<!--TH:text:${k}-->`,

  // 2. Attribute value:  <a href={TH.attr('ctaUrl')}>...</a>
  //    Post-process:     <a th:href="${ctaUrl}" href="#">...
  attr: (k: string) =>
    `__TH_ATTR_OPEN__${k}__TH_END__`,

  // 3. Style attribute value:
  //    <td style={TH.style('color', 'brandColor')}>...
  //    Post-process: <td th:style="...">...
  style: (prop: string, k: string) =>
    `__TH_STYLE__${prop}__${k}__TH_END__`,

  // 4. URL with params: <a href={TH.urlParam('confirmUrl', 'token')}>
  //    Post-process: <a th:href="@{${confirmUrl}(token=${token})}">
  urlParam: (urlKey: string, paramKey: string) =>
    `__TH_URLPARAM__${urlKey}__${paramKey}__TH_END__`,

  // 5. CSS value inside <style> block:
  //    <style>{`.btn { color: ${TH.cssVar('brandColor')}; }`}</style>
  //    Post-process: <style th:inline="css">.btn { color: [[${brandColor}]]; }</style>
  cssVar: (k: string) =>
    `__TH_CSSVAR__${k}__TH_END__`,

  // 6. MSO conditional attribute:
  //    <!--[if mso]><v:roundrect href={TH.msoAttr('ctaUrl')}>...
  //    Post-process: <!--[if mso]><v:roundrect th:href="${ctaUrl}" href="#">...
  msoAttr: (k: string) =>
    `__TH_MSOATTR__${k}__TH_END__`,

  // i18n no-args (HTML-comment sentinel for text positions):
  //    <I18n k="email.otp.subject" />
  //    Post-process: <span th:text="#{email.otp.subject}"></span>
  i18n: (k: string) =>
    `<!--TH:i18n:${k}-->`,

  // i18n with args (for RU plurals + date format):
  //    <I18n k="email.reminder.body" args={['hoursUntil']} />
  //    Post-process: <span th:text="#{email.reminder.body(${hoursUntil})}"></span>
  i18nArgs: (k: string, args: readonly string[]) =>
    `<!--TH:i18nArgs:${k}:${args.join(',')}-->`,
};
```

**Build-time fail-fast** (mandatory):
- After post-process, grep every output file for any remaining
  `__TH_*__` substring → build fails with `[file]: residual sentinel
  detected: <substring>`.
- Same check for `<!--TH:` HTML-comment residue.
- Same check for legacy `THYMELEAF:` prefix (existing pipeline guard).

**Unit tests** (Node, `scripts/test/`):
- 7 happy-path tests, one per placement + i18nArgs.
- 1 leak detector negative test (sentinel present, post-process disabled → expected fail).
- 1 nested case test (`TH.attr` inside MSO conditional inside table).
- 1 **fuzz test**: 1000 random sentinel-in-context combinations through
  post-process; assert no leak, no double-substitution, no escaped-but-not-resolved.

### 1.3 — i18n bridge component with plural args

```tsx
// src/main/resources/email-src-rx/_components/I18n.tsx
import { TH } from '../_lib/thymeleaf-bridge';

interface I18nProps {
  k: string;                  // i18n key
  args?: readonly string[];   // for plurals + format: ['hoursUntil', 'amount']
}

export const I18n = ({ k, args }: I18nProps) => (
  <>{args && args.length > 0 ? TH.i18nArgs(k, args) : TH.i18n(k)}</>
);

// For subject lines: never go through React render.
// Subjects rendered via Spring MessageSource directly.
```

Test:
- 3 happy-path unit tests for keys present in both `email.properties`
  and `email_ru.properties` (no args, 1 arg, 2 args).
- 1 **plural rendering test**: invoke `MessageSource.getMessage(...)`
  through Spring with a plural key (`email.reminder.body` for 1, 2, 5
  hours) → asserts RU output is grammatically valid for each case.
- 1 negative test: missing key (`email.does.not.exist`) → Spring
  `NoSuchMessageException` (preserves `useCodeAsDefaultMessage = false`).

### 1.4 — Pilot THREE templates (revised from two)

Per reviewer: cover small + complex + plural surfaces.

- **Pilot A: `otp-login`** — smallest. Exercises: i18n no-args, single
  CTA button, security category, `TRANSACTIONAL_UNTRACKED` hardcoded
  path.
- **Pilot B: `booking-confirmed`** — table layout, dark-mode block,
  MSO conditional `<v:roundrect>` button, multiple dynamic fields,
  CID logo + hosted hero image.
- **Pilot C: `reminder-1h`** — plural-rule path (RU 4-form), date/time
  format (RU `dd.MM.yyyy HH:mm`), short body.

Each pilot:
- Port MJML → `.tsx` in `email-src-rx/`.
- Build produces `templates/email-rx/<name>.html`.
- `MjmlVsReactEmailSemanticDiffTest` lights up.
- `app.email.engineByTemplate.<name> = REACT_EMAIL` in
  `application-staging.yml` for staging soak.

### 1.5 — Phase 1 GATE: 7-client × 3-template × 2-locale parity

Mandatory RU-market test matrix (no skipping):

| Client | Why P0/P1/P2 |
|---|---|
| Yandex Mail web | RU P0 |
| Yandex Mail iOS | RU P0 mobile |
| Mail.ru web | RU P0 |
| Outlook 2019 / 2021 Windows desktop (MSO renderer) | RU enterprise P0 |
| Gmail web | International P1 |
| iOS Mail (latest 2 versions) | International P1 |
| Apple Mail desktop dark mode | P2 (dark mode visual) |

Per-template per-client per-locale checks include:
- Visual fidelity vs current MJML (open both in adjacent tabs).
- **Images with "show external images" toggle BOTH ON and OFF**
  (Yandex Mail / Mail.ru / Outlook default to OFF for new senders).
  CID-attached brand images must render with OFF; hosted images
  acceptable to be blocked but alt-text must show.
- Dark-mode toggle ON and OFF (where client supports).
- RU character rendering (no mojibake; correct hyphenation).
- Plural rendering on `reminder-1h`: 1 hour, 2 hours, 5 hours, 0 hours.
- Subject line rendering in inbox preview pane.
- Preheader text rendering in inbox preview pane.

Total: 3 templates × 7 clients × 2 locales × 2 image-toggles = 84
data points. Realistic: ~3 hours of focused QA.

**Two-eyes signoff** (adapted to team size): primary review by Kirill;
Claude pair-reviews the matrix output (each cell explicitly marked
✅ / ⚠️ / ❌ in a checklist). Both signed off in GATE decision PR.
If a second engineer is available for some cells (Yandex Mail web is
trivial second-look candidate), prefer it.

**If parity fails on Outlook MSO or Yandex Mail**:
- STOP and document failure mode in
  `docs/email-migration-baseline.md`.
- Update ADR with "stay-on-MJML" decision.
- Dismiss Dependabot alerts with `not_used` reason text from ADR.
- Phase 0 artefacts remain useful for any future attempt.
- Reclaim §11.5 Phase D timeline.

**If parity passes**: proceed to Phase 2.

### 1.6 — Image strategy validation in Phase 1

Phase 1 acceptance includes the empirical CID-vs-hosted test:
- CID logo on both pilots (B + C); render in 7 clients with images OFF.
- Hosted hero image on pilot B; render in 7 clients with images OFF
  → alt text shows; with images ON → image renders.
- Document `static.qleex.com` HTTP 200 + Cache-Control + no Set-Cookie
  + no auth + DKIM-aligned reverse DNS (via `dig +x`).
- If hosted-image domain not yet provisioned, this is a Phase 0
  blocker (added to Phase 0 deliverables).

### 1.7 — Subject + preheader path verified

- Phase 0.1 audit confirmed subjects + preheaders rendered via Spring
  `MessageSource`, NOT React.
- Extended `EmailTemplateRendererTest` (sentinel-free subject assertion, Phase 0.5) is green for all 3 pilots × RU + EN.
- If audit found subject going through React: refactor BEFORE Phase 1
  pilot lands (red-flag escalation; subject regression in inbox preview
  is most-visible user-facing regression).

---

## Phase 2 — Shared component library (in-repo, 2 days)

Components live in Qleex repo through Phase 4; extracted in Phase 5.

Files (NEW — custom-built):
- `_components/Layout.tsx` — html shell with `<html lang>` runtime hook
  via `data-th-lang` post-process alias (Phase 1.5 fix for en-locale
  pilots), `<Head>` composition slot, body wrapper. SHIPPED.
- `_components/HeadMeta.tsx` — extracted from Layout in Phase 2.2:
  charset, viewport, color-scheme + supported-color-schemes meta,
  `<title>` with `[[${subject}]]` hook, dark-mode `<style>` block
  with 7 brand-class CSS hooks. SHIPPED.
- `_components/Header.tsx` — brand logo (via custom `<Img>`) + violet
  accent divider. SHIPPED.
- `_components/LegalFooter.tsx` — 38-ФЗ identity + 152-ФЗ purpose
  disclosure + RFC 8058 manage link + legal entity (INN/OGRN/address)
  + support email + privacy/terms. Show conditionals for optional
  fields. **HIGH bug fix Phase 1 review (commit 66b6734)**: `<Text>`
  → `<div>` for legal-entity block because `<th:block>` post-process
  output is block-level and HTML5 auto-closes `<p>` on it. SHIPPED.
- `_components/Button.tsx` — emits `<v:roundrect arcsize="50%">` MSO
  VML inside `<!--[if mso]>...<![endif]-->` conditional + modern
  `<a>` fallback in `<!--[if !mso]><!-- -->...<!--<![endif]-->`
  conditional, both honor the THYMELEAF: href post-process. **HIGH
  bug fix Phase 2 review (commit 68494c7)**: arcsize default 25% →
  50% (radius regression from 12px to 6px), width 200 → 220 for
  Russian CTA labels, runtime href + label non-empty checks. SHIPPED.
- `_components/Img.tsx` — `kind: 'hosted' | 'cid' | 'cid-with-fallback'`
  (only hosted implemented today; CID throws with pointer to
  Phase 2b prerequisite). **HIGH bug fix Phase 2 review (commit
  68494c7)**: WCAG-compliant `decorative={true}` prop for `alt=""`
  + `role="presentation"`. SHIPPED.
- `_lib/tokens.ts` — brand colors + Cyrillic-safe font stacks
  (`Inter, "Helvetica Neue", Helvetica, Arial, sans-serif` for body,
  `Lora, Georgia, "Times New Roman", serif` for display, `Arial`
  MSO override). SHIPPED.

Planned-as-NEW but DELIBERATELY NOT CREATED (Phase 2 closeout deviation
— if you grep `_components/` and these files are absent, that's by
design, not regression):
- `_components/Text.tsx`, `_components/Box.tsx`, `_components/Divider.tsx`,
  `_components/Preheader.tsx` — `@react-email/components` already exports
  `<Text>`, `<Section>` / `<Container>`, `<Hr>`, `<Preview>` with
  correct table-based layout + Outlook MSO directives baked in. Pilots
  import the primitives directly from `@react-email/components`. Custom
  thin wrappers would add zero functionality. Phase 5 may revisit when
  the shared-with-qleex-web workspace package needs branded variants
  (`<QleexText variant="heading">` etc.); for Phase 2-3 we ship upstream
  primitives directly. The brand-class hooks `qleex-card`, `qleex-bg`,
  `qleex-footer-bg` etc. are applied via `className=` on upstream
  components and the dark-mode CSS targets them.

Special: `Button.tsx` emits `<v:roundrect>` MSO conditional fallback.

Acceptance:
- 3 pilots refactored to use shared components.
- Semantic-diff still passes.
- **`EmailHeadDarkModeTest`** (NEW): head section dark-mode meta +
  media query CSS byte-equivalent to MJML baseline (extracted from
  `email-snapshots/`).
- **`OutlookButtonHasVmlFallbackTest`** (NEW; replaces vague
  `OutlookMsoConditionalTest`): every `<Button>` output contains
  `<v:roundrect>` inside MSO conditional comment.
- Existing `EmailAccessibilityTest` continues to pass for the migrated
  templates (WCAG-AA: `<html lang>`, alt text, heading order, anchor
  text). NO new accessibility test created — extend matrix only.

---

## Phase 3 — Template migration waves (6 batches, 7-9 days)

34 templates total. Each wave is one or two PRs; each PR adds `.tsx`
files, keeps MJML versions intact, sets per-template engine flag for
migrated templates to `REACT_EMAIL`.

### Per-wave CI gates (blocking)

- `MjmlVsReactEmailSemanticDiffTest` green for wave's templates.
- `EmailTemplateRendererTest` (parametrised, 8 headers) green RU + EN
  + applicable roles.
- Extended `EmailTemplateRendererTest` (sentinel-free subject + preheader DOM presence assertions) green.
- `EmailHtmlSnapshotTest` updated; PR diff reviewed.
- `EmailAccessibilityTest` green: every `<img>` has non-empty alt;
  primary text color contrast ≥ 4.5:1 (WCAG-AA).
- No `th:utext` substrings (build grep).
- No sentinel residue (build grep).
- No UTF-8 BOM (build assert).
- 80 KB size cap.
- `verify-email-build-deterministic` green.
- Manual cross-client on highest-risk template in the wave: Yandex
  Mail web + Yandex Mail iOS + Outlook 2019 Windows minimum.

### Wave 3.1 — Security & OTP (5 templates)

`otp-login` (piloted), `password-changed`, `account-locked`,
`new-device-login`, `magic-link-login`.

Extra audit per PR: diff for any config-set string in
`OtpEmailService` / `LifecycleEmailService`. They should be unchanged.

### Wave 3.2 — Account & Compliance (4)

`account-welcome`, `account-deletion-confirmed`, `email-change-verify`,
`data-export-ready`. 152-ФЗ purpose footer renders identically.

### Wave 3.3 — Booking lifecycle (12, split into 3.3a + 3.3b)

PR 3.3a (events): `booking-created`, `booking-confirmed` (piloted),
`booking-cancelled`, `booking-completed`, `booking-rescheduled`,
`booking-no-show`, `booking-reassigned`.

PR 3.3b (reminders + recurring): `reminder-24h`, `reminder-1h`
(piloted), `review-created`, `recurring-series-created`,
`recurring-series-cancelled`.

Reminders run on tight scheduler; soak in staging before Phase 3
cutover.

### Wave 3.4 — Engagement & marketing (4)

`daily-summary`, `abandoned-booking-recovery`, `aftercare-instructions`,
**`campaign-body`** (§11.5).

**`campaign-body` re-approval** (per §11.5 V56 two-operator rule):
1. Migrate to `.tsx`.
2. Compile, semantic-diff vs baseline.
3. Obtain fresh 2-operator approval on the migrated HTML via existing
   `email_campaigns.approved_by_user_id` flow.
4. PR description documents approver IDs.

If 2-operator re-approval blocked, exclude `campaign-body`; schedule
re-approval as follow-up commit.

### Wave 3.5 — Receipts (3) — fiscal compliance

`payment-receipt`, `refund-receipt`, `tip-receipt`. Payments=OFF.

- `FiscalReceiptStructureTest`: FN / FD / FPD / line-item rows /
  totals DOM hierarchy + order preserved across RU + EN.
- PR description: payments-domain sign-off (engineer who shipped V19/V20
  money-as-Long migration confirms fiscal placement).
- **Keep MJML version live via per-template override** until 30 days
  after payments flag flips. Per-template `engineByTemplate` stays at
  `MJML` for these 3 until payments + migration both stable.

### Wave 3.6 — Tail (4-6)

`gift-card-activated`, `waitlist-slot-available`, plus templates
discovered in Phase 0.1 final inventory.

### End of Phase 3 — Cutover (separate isolated release)

After all waves merged + all per-template flags = `REACT_EMAIL` (except
receipts on hold):

- **Gameday rehearsal** on staging before prod (per reviewer):
  - Deploy cutover commit to staging.
  - Kirill executes `docs/runbooks/email-engine-cutover.md`
    end-to-end including: flip default to `REACT_EMAIL`, flip one
    template back to `MJML` via override, observe metrics + audit
    events, flip forward.
  - Record duration + any deviations from runbook; update runbook.
  - Send-a-real-email matrix on staging (5 representative templates ×
    5 clients).
  - 72h staging soak; synthetic-send corpus covers every template
    daily.
- **Cutover commit** ships alone:
  - Flips `app.email.engine` default `MJML` → `REACT_EMAIL` in
    `application-prod.yml`.
  - Removes per-template `REACT_EMAIL` overrides (now default).
  - Keeps per-template `MJML` overrides for receipts.
  - Emits `EMAIL_ENGINE_FLIPPED` audit event at deploy.
- Prod canary: 7-day staged ramp via per-template override map starting
  with low-stakes templates (`daily-summary`), graduating to
  high-volume (`booking-confirmed`, `reminder-1h`), with OTP/security
  last.

---

## Phase 4 — Retire MJML (1 day, automated soak gate)

> **STATUS (2026-05-18): script ready, blocked on cutover + soak.**
> `deploy/scripts/phase4-mjml-retire.sh` prepared in commit
> `<this commit>`. The script's precheck verifies the trigger
> conditions (Phase 3 cutover landed, no per-template MJML override,
> ≥30 .tsx files in email-src-rx/, working tree clean), then prompts
> the operator for explicit 14-day-soak confirmation before touching
> any file. Operator playbook: `docs/runbooks/phase4-mjml-retire.md`.
>
> What the script automates:
> - `git rm -r` MJML sources (email-src/) + compiled outputs (templates/email/)
> - `git mv` email-src-rx/ → email-src/ AND templates/email-rx/ → templates/email/
> - sed-patches the 3 Kotlin files that reference `email-rx/` paths
>   verbatim (EmailTemplateRenderer, EmailTemplateConfig, EmailEngineFlag)
> - drops `mjml` + `juice` from package.json, runs `npm install`
> - `git rm` MjmlVsReactEmailSemanticDiffTest.kt
> - runs `./gradlew compileEmailTemplates && ./gradlew test ktlintMainSourceSetCheck`
>   as a gate before declaring success
> - prints an operator checklist for items requiring human judgment
>   (CLAUDE.md prose, Dependabot dismissal, plan-doc status)
>
> What the script does NOT do:
> - push (operator reviews + commits + pushes manually)
> - touch EmailEngineFlag plumbing (kept 30 days post-retire per plan
>   recommendation; Phase 4b removes)
> - update prose docs (context-sensitive — checklist enumerates them)
> - dismiss Dependabot alerts (GitHub UI interaction)
> - update build-email-templates.js .mjml branch (cannot delete
>   multi-line function safely via sed — checklist item)
>
> Dry-run capability: `bash deploy/scripts/phase4-mjml-retire.sh --dry-run`
> lets operator preview the full procedure against the live config
> before touching anything. Today's dry-run correctly fails at A.2
> precheck because the engine flag in application-prod.yml is still
> default MJML pre-cutover.

Phase 4 trigger is AUTOMATED via `email-migration-soak-status` panel.
Manual confirmation reads dashboard; doesn't track by memory.

Trigger conditions (all four for 14 consecutive days):
1. All 34 templates on `REACT_EMAIL` with zero `MJML` override active.
2. `email.render.error` counter = 0 over the 14-day window.
3. Per-template bounce-rate delta ≤ +1pp vs pre-migration baseline.
4. Zero open GitHub issues tagged `email-render-regression`.

**Conditional**: if condition 1 not met (e.g., receipts on hold for
payments), Phase 4 doesn't fire. Escalation: template stuck on MJML
for 30+ days → product decision (rewrite or kill category).

When green for 14 days:
- Delete `src/main/resources/email-src/` (34 .mjml + 3 partials).
- Delete `src/main/resources/templates/email/` (34 .html).
- Rename `templates/email-rx/` → `templates/email/` (steady-state path
  restored).
- Update `EmailTemplateRenderer` to drop engine-flag branching (since
  Phase 5 cleanup also drops `EmailEngineFlag`); OR keep flag for
  another 30 days as paranoia (recommended).
- Update `build-email-templates.js` to drop `.mjml` branch.
- Remove `mjml` from `package.json`; `npm install`; verify
  `npm ls mjml html-minifier` empty.
- Delete `MjmlVsReactEmailSemanticDiffTest`.
- Phase 4 does NOT delete `src/test/resources/email-snapshots/` — they remain the regression baseline for react-email output going forward (with golden snapshots updated to match react-email output during Phase 3 waves).
- Update `CLAUDE.md`, `docs/runbooks/email-templates.md`,
  `~/.claude/rules/common/email-templating.md`, `docs/plans/email-system.md` —
  replace MJML mentions with react-email.
- Dependabot alerts auto-close OR manual dismiss
  `fixed_via_react_email_migration`.

---

## Phase 4b — Retire EmailEngineFlag plumbing (30 days post-Phase-4)

> **STATUS (2026-05-18): script ready, blocked on Phase 4 + 30-day window.**
> `deploy/scripts/phase4b-engine-flag-retire.sh` prepared. Sister to the
> Phase 4 script; closes the loop on the migration's engine-selector
> architecture once the 30-day paranoia rollback window expires.
>
> What the script automates:
> - `git rm` of EmailEngineFlag.kt (enum + Properties + Flag + Validator),
>   EmailEngineAuditEmitter.kt (Phase 6.6), EmailMigrationStatusController.kt,
>   EmailEngineAuditEmitterTest.kt
> - `git rm` of the email-migration Grafana dashboard + cutover runbook
> - 4 single-line sed-patches removing `engine` Micrometer tags + test seeds
> - awk block-delete of `app.email.engine` + `engine-by-template` in
>   application.yml
> - sed-delete of `engine: react_email` in application-prod.yml
>
> What the script does NOT automate (operator checklist):
> - The 4-line `when(engineFlag.resolve(template))` block in
>   EmailTemplateRenderer.kt — line numbers WILL drift over 30 days; sed
>   targeting is too fragile.
> - Constructor + import cleanup in EmailTemplateRenderer / LifecycleEmailService
>   / YandexPostboxEmailProvider (remove `engineFlag` param + import).
> - Prose updates to CLAUDE.md / runbooks / plan doc.
>
> Script's verify step EXPECTS compileKotlin to fail post-sed (the checklist
> edits haven't applied yet) and reports the fail as PASS — operator applies
> checklist, then runs verify manually. Documented inline + in
> `docs/runbooks/phase4b-engine-flag-retire.md`.
>
> Dry-run today correctly fails A.2 precheck because Phase 4 hasn't run
> (email-src-rx/ still exists). When Phase 4 lands, this script's precheck
> flips green.

---

## Phase 5 — Shared package with qleex-web (3-4 days, post-Phase 4)

> **STATUS (2026-05-18): DONE ahead of plan.** Executed BEFORE Phase 4
> per user instruction "давай делать phase 5 сначала на топ уровне".
> Plan said "post-Phase 4" but components were already stable through
> Wave 3.6 (commits `cbaf531..3fad86e` in Qleex), so the boundary shift
> was safe. Acceptance criteria met; CI auth follow-up needed before
> any master merge.
>
> Commits landed:
> - `qleex-git/email-components` master `5b978f0` → `7b12372` (v0.1.0 tag)
> - `qleex-git/Qleex` mac-dev `daffead..7dc083a` (3 commits: extract +
>   adopt + SHA-bump)
> - `qleex-git/qleex-web` mac-dev `7f0561e..c1d3cd0` (1 commit: tokens
>   adoption in `global-error.tsx`)

### 5.1 — Distribution decision (per Phase 0 ADR)

- ✓ NEW repo `qleex-git/email-components`.
- ✓ Package name `@qleex/email-components`.
- ✓ Distribution: **git-URL SHA-pinned** — **`git+https://`** form chosen
  over `git+ssh://` because gh CLI on Mac defaults to HTTPS credential
  helper; SSH would have required per-developer SSH-key setup. CI uses
  the same HTTPS form with a fine-grained PAT (see CI auth section).
- ✓ NOT npm public registry (sanctions exposure).
- ✓ NOT GH Packages alone (single-registry runtime dep).
- **Repo visibility: PRIVATE** (user decision 2026-05-18) — adds CI
  auth complexity but eliminates brand-impersonation risk surface.
- **Vendored fallback at `vendor/email-components/`: DEFERRED to Phase
  5b** — current emergency-recovery path is to clone the repo + use
  `npm install file:../email-components`. Document this in a follow-up.

### 5.2 — Migration (DONE)

1. ✓ Moved `_components/` + `tokens.ts` + `thymeleaf-bridge.tsx` (the
   bridge was needed by LegalFooter so it had to come along) from Qleex
   into the new repo.
2. ✓ `peerDependencies` on `react ^18 || ^19` (widened during Phase 5.3
   to match react-email/components own range — qleex-web is React 19.2.3)
   + `@react-email/components >=0.0.32` (optional — tokens-only consumers
   like qleex-web don't need it installed).
3. ✓ v0.1.0 tag at `5b978f0` (initial); v0.1.0 ref moved at `7b12372`
   after the React-19 widening (see git history). Future bumps follow
   manual semver per the runbook.
4. ✓ Qleex `package.json` uses
   `git+https://github.com/qleex-git/email-components.git#<sha>`.
5. ✓ qleex-web installs the dep; initial integration is
   `src/app/global-error.tsx` consuming `colors.violet`, `colors.dark`,
   `colors.textSecondary`, `colors.warmWhite`, `colors.surfaceAccent`
   (5 brand-hex literals replaced). global-error was the natural target —
   it's the only TypeScript file in qleex-web that hardcodes brand hexes
   (it can't depend on globals.css because it renders when the app
   router is broken).
6. ✓ Runbook `docs/runbooks/email-components-upgrade.md` documents the
   coordinated bump procedure + CI PAT setup + rotation cadence.

### 5.3 — Acceptance (PASSED)

- ✓ `./gradlew compileEmailTemplates` produces **byte-identical** output
  to Phase 3 final (`git diff --stat templates/email-rx/` empty after
  `--rerun-tasks`). The extraction is purely a source-level boundary
  shift; runtime behaviour unchanged.
- ✓ qleex-web `npm run lint` + `npx tsc --noEmit` + `npx vitest run`
  (343 files / 2988 tests) + `npm run build` green.
- ✓ 1 qleex-web page consumes `tokens.ts` (`global-error.tsx`).

### 5.4 — CI auth follow-ups (REMAINING)

Status before any master merge of mac-dev:
- `EMAIL_COMPONENTS_TOKEN` secret needs to be added in BOTH
  `qleex-git/Qleex` and `qleex-git/qleex-web` repo settings. Kirill
  creates the fine-grained PAT manually via GitHub UI — instructions
  in `docs/runbooks/email-components-upgrade.md`.
- Composite action at
  `.github/actions/setup-email-components-auth/` is wired into 3 Qleex
  workflows (backend-ci × 2 jobs, codeql-backend) + 6 qleex-web
  workflows (frontend-ci build job, codeql-frontend, bundle-analyzer,
  lighthouse-pr, e2e, synthetic).
- Without the secret, those CI jobs will fail at the auth step's
  validation check with a clear error pointing at the runbook.

---

## Phase 6 — Verification + ops (2 days)

### 6.1 — Build/test green

- `./gradlew build` + `./gradlew test` green.
- qleex-web full suite green.
- `npm ci` clean install on both repos.
- All CI gate jobs green.

### 6.2 — Send-a-real-email matrix

5 representative templates (otp-login, booking-confirmed,
daily-summary, account-welcome, campaign-body) × 5 clients (Yandex
Mail, Mail.ru, Gmail, Outlook 2019 Windows, iOS Mail) sent from
staging to internal addresses.

Verify per send:
- Visual fidelity vs baseline.
- All 8 compliance headers in raw RFC 5322 source.
- Message-ID format.
- List-Unsubscribe URL + mailto.
- UTF-8 RU characters (no mojibake, no BOM-induced stray char).
- Dark-mode CSS applies (iOS Mail + Apple Mail dark).

### 6.3 — Synthetic monitoring

> **STATUS (2026-05-18): DONE.** Implemented as a Spring `@Scheduled`
> daemon — `EmailSyntheticTemplateMonitor` — that renders + sends every
> active template × {ru, en} once daily (04:00 UTC) to a single
> engineering-controlled mailbox. Render-time exceptions, send-time
> Postbox errors, and async bounce/complaint/delivery webhook events
> are bucketed to separate `email.synthetic.*` Prometheus counters.
> 5 Grafana alert rules cover the failure modes (render fail / bounce
> immediate page, send fail / complaint warning Slack,
> did-not-run-in-25h warning Slack). 14 unit tests green
> (monitor behaviour + startup validator).
>
> Files: `notifications/synthetic/{EmailSyntheticProperties,
> EmailSyntheticStartupValidator, EmailSyntheticTemplateMonitor}.kt`,
> webhook bucket extension in `PostboxWebhookEventDispatcher`,
> `deploy/monitoring/prometheus/rules/email-synthetic.yml`,
> `docs/runbooks/email-synthetic-monitor.md`.
>
> Pre-prod-enable steps (operator):
> 1. Provision `synthetic@qleex.com` mailbox; verify engineering
>    receives.
> 2. Add `EMAIL_SYNTHETIC_RECIPIENT=synthetic@qleex.com` +
>    `EMAIL_SYNTHETIC_ENABLED=true` to Lockbox `qleex-prod-app-env`,
>    `fetch-secrets.sh`, restart pods.
> 3. Verify Prometheus loads the new rule file (no reload needed —
>    `rule_files:` glob picks it up).
>
> Defaults OFF on all profiles including prod. Boot validator blocks
> startup on `enabled=true` + blank/colliding/public-domain recipient
> to prevent silent monitor failure.

Cron job sends a probe of every active template daily to a monitored
inbox; alert on bounce/complaint/render-failure. Sits forever (not
migration-specific).

### 6.4 — Postbox compatibility check

- Send 5 representative templates as real campaigns (small audience)
  through Postbox.
- Verify dashboard shows no `MessageRejected` /
  `MailFromDomainNotVerified` / `BadRequestException`.
- Confirm link-rewriting works on TRACKED config-set (when applicable).

### 6.5 — Operational metrics

- `email.send.engine{engine=REACT_EMAIL,template}` counter > 0 for
  every active template.
- `email.render.error` counter = 0 over 72h.
- `email.templates.loaded{engine=REACT_EMAIL}` gauge = expected count.
- Bounce-rate dashboard annotated with cutover timestamp; no per-template
  regression > 1pp.

### 6.6 — Audit-chain integrity

> **STATUS (2026-05-18): DONE.** New
> `notifications/content/EmailEngineAuditEmitter` `@EventListener(ApplicationReadyEvent)`
> records the active email-engine configuration as an
> `EMAIL_ENGINE_FLIPPED` audit entry on every pod boot where state
> differs from the Phase 0 baseline (default=MJML, empty overrides).
> The V25 hash chain in `audit_events` is action-agnostic (action is a
> free-form TEXT column, not enum-constrained), so the new action value
> participates in the chain identically to all existing events — the
> "chain integrity check passes" criterion is automatic.
>
> Behaviour:
> - Baseline state → silent (no audit noise on the dominant
>   pre-cutover pod boots).
> - Default flipped OR overrides populated → emit one combined entry
>   per pod-boot with JSON metadata `{engine, overrides}`.
>
> 6 unit tests pin: baseline-silent, default-flipped, overrides-only,
> combined, RFC-8259-valid JSON metadata, reason text references
> ADR + phase for searchable forensics.
>
> Multi-pod redundancy (N identical entries on cluster restart) is
> accepted — the chain stays integrity-valid and SRE forensics queries
> by time-range, not uniqueness. Distributed-lock dedup would add
> complexity for no operational gain.
>
> File: `src/main/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitter.kt`.

- `EMAIL_ENGINE_FLIPPED` events present in V25 chain for every config
  change.
- Chain integrity check passes (existing test).

### 6.7 — DNS pre-flight + §11.5 readiness

> **STATUS (2026-05-18): scripts audited + extended; runtime PASS gated
> on Windows-side ops work.** Both scripts existed pre-Phase-6.7; this
> phase audited them, fixed one real bug, and extended the readiness
> script to cover Phase 6.3 + 6.6 additions.
>
> **DNS script (`check-email-dns.sh`) bug fixed**: SPF check rejected
> `v=spf1 redirect=_spf.yandex.net` as "missing Postbox include" — but
> per RFC 7208 §6.1, `redirect=` is the canonical SPF mechanism for
> domain owners chained through another domain's SPF. qleex.com today
> publishes this form (Yandex 360 / Mail for Domains setup). Fix: accept
> both `include=postbox.cloud.yandex.net` AND
> `redirect=_spf.yandex.net` (and the Postbox-specific
> `redirect=postbox.cloud.yandex.net` variant). Verified locally:
> `bash deploy/scripts/check-email-dns.sh qleex.com` now shows SPF as ✓.
>
> **Readiness script (`check-email-campaigns-readiness.sh`) extended**:
> Added 3 new sections (11-13) covering:
> - §11: `EMAIL_ENGINE` Lockbox value aligns with migration-phase
>   expectation (default `mjml`; operator overrides to `react_email`
>   at cutover).
> - §12: synthetic-template monitor configuration (Phase 6.3) — verifies
>   `EMAIL_SYNTHETIC_ENABLED` + `EMAIL_SYNTHETIC_RECIPIENT` coexist
>   correctly. Catches the "enabled=true + blank recipient" boot
>   validator throw before deploy.
> - §13: Prometheus has `email-synthetic-*` rule groups loaded
>   (shipped in Phase 6.3).
>
> **Current state vs script PASS criteria**:
> - DNS script against `qleex.com`: 7 errors, 1 warning — Postbox DNS
>   records (DKIM × 3, DMARC, MTA-STS, TLS-RPT) not yet provisioned.
>   Windows-side `tofu apply` is the resolution; Mac is intentionally
>   code-only per CLAUDE.md TEMP.
> - Readiness script against staging: NOT runnable from Mac (needs `yc`
>   auth, `aws` Postbox profile, `ADMIN_TOKEN`, `GRAFANA_API_TOKEN` —
>   all Windows-side).
>
> Operator status report written to
> `docs/runbooks/email-readiness-status-2026-05-18.md` — living
> document, ✗ → ✓ as rows resolve.

- `deploy/scripts/check-email-dns.sh` passes.
- `deploy/scripts/check-email-campaigns-readiness.sh staging` exits 0.

---

## Critical files reference

| File | Role |
|---|---|
| `scripts/build-email-templates.js` | EXTEND Phase 1 (file-extension gate, BOM check, fail-fast leak); CLEAN Phase 4 |
| `build.gradle.kts:239-272` | NO CHANGE |
| `package.json` | UPDATE Phase 1 (+react-email +tsx); UPDATE Phase 4 (-mjml) |
| `EmailTemplateRenderer.kt` | UPDATE Phase 0 (engine flag read + render-failure wrap); CLEAN Phase 4 |
| `EmailDeliveryService.kt`, `YandexPostboxEmailProvider.kt`, `PostboxWebhookController.kt`, `OtpEmailService.kt`, `LifecycleEmailService.kt`, `BookingEmailSmsNotificationHandler.kt` | UNCHANGED |
| `EmailPreviewController.kt` | OPTIONAL: add `?engine=&compare=true` for QA Phase 3 |
| `EmailEngineProperties.kt` | NEW Phase 0 |
| `EmailEngineFlag.kt` | NEW Phase 0 (`PaymentsFeatureFlag.require()` pattern) |
| `AuditService.kt` | UNCHANGED (existing `.log(...)` API used; verified signature 9 fields) |
| `DomainEventType` enum | ADD `EMAIL_ENGINE_FLIPPED` + `EMAIL_TEMPLATE_OVERRIDE_CHANGED` Phase 0 (Kotlin enum only — no Flyway migration; `audit_events.action` is TEXT with no CHECK constraint per `V1__init.sql:5`) |
| `LifecycleEmailService.kt` (and other callers of `email.render.error` counter) | EXTEND Phase 0 — add `engine` + `locale` tags to existing counter |
| `EmailTemplateRendererTest.kt` | EXTEND Phase 0 — assert subject sentinel-free + preheader DOM presence (merges in what would have been `EmailSubjectI18nTest` + `EmailPreheaderTest`) |
| `EmailHtmlSnapshotTest.kt` | EXISTING; UPDATE snapshots per Phase 3 wave |
| `src/test/resources/email-snapshots/*.html` × 68 | EXISTING — IS the regression baseline (no new `email-baseline/` directory needed) |
| `MjmlVsReactEmailSemanticDiffTest.kt` | NEW Phase 0; DELETE Phase 4 |
| `EmailHeadDarkModeTest.kt` | NEW Phase 2; permanent |
| `OutlookButtonHasVmlFallbackTest.kt` | NEW Phase 2; permanent |
| `EmailAccessibilityTest.kt` | **EXISTING** — extend matrix only (do not recreate) |
| `FiscalReceiptStructureTest.kt` | NEW Wave 3.5; permanent |
| `messages/email/email.properties` (EN default) + `messages/email/email_ru.properties` (RU) | UNCHANGED (verified location + filename direction in audit) |
| `templates/email/*.html` × 34 | UNCHANGED through Phase 3; deleted Phase 4 (renamed from email-rx/) |
| `templates/email/*.txt` × 34 | UNCHANGED ENTIRELY (hand-written) |
| `templates/email-rx/*.html` × 34 | NEW per Phase 3 wave; renamed Phase 4 |
| `email-src/` × 34 .mjml + 3 partials | UNCHANGED through Phase 3; deleted Phase 4 |
| `email-src-rx/` | NEW Phase 1 onwards |
| `email-src-rx/_lib/thymeleaf-bridge.ts` | NEW Phase 1 (extends current thin href-only regex to 6 positions) |
| `email-src-rx/_components/I18n.tsx` | NEW Phase 1 |
| `email-src-rx/_components/{Layout,HeadMeta,Header,LegalFooter,Button,Text,Box,Divider,Img,Preheader}.tsx` | NEW Phase 2 |
| `email-src-rx/_lib/tokens.ts` | NEW Phase 2 (Cyrillic fallback stacks) |
| `EmailTemplateConfig.kt:49-52` | UNCHANGED (Thymeleaf cache config lives here, not in profile YAML — cutover runbook references) |
| `_partials/header.mjml:8-15` | EXTEND Phase 2 to add CID brand-logo alongside hosted (per ADR image strategy) |
| `docs/adr/0012-react-email-migration.md` | NEW Phase 0 |
| `docs/email-migration-baseline.md` | NEW Phase 0; UPDATE Phase 6 |
| `docs/plans/react-email-migration.md` | THIS FILE — committed after approval |
| `docs/runbooks/email-engine-cutover.md` | NEW Phase 3 |
| `docs/runbooks/email-components-upgrade.md` | NEW Phase 5 |
| `docs/runbooks/email-templates.md`, `~/.claude/rules/common/email-templating.md`, `CLAUDE.md` | UPDATE only at Phase 4 |
| `deploy/monitoring/grafana/dashboards/email-migration.json` | NEW Phase 0 |
| `.github/workflows/verify-email-build.yml` | NEW Phase 0 (deterministic + leak + utext + size + subject + baseline-PII gates) |

---

## Acceptance criteria (consolidated)

### Functional
- Every template renders to compiled HTML with all 8 compliance headers.
- Every output contains zero `__TH_*__`, `<!--TH:`, `THYMELEAF:`, `??`
  literal substrings (CI fail-fast).
- No template uses `th:utext` (CI grep).
- `/api/v1/admin/email-preview/<name>?locale=&role=&engine=&compare=true`
  returns 200 valid HTML for every template × locale × applicable role.
- Send-a-real-email matrix passes for 5 representative templates × 5
  clients.
- Subjects + preheaders non-empty, sentinel-free, for every template × locale.
- RU plural keys render grammatically valid for 1/2/5/many cases.
- Every `<img>` has non-empty alt (CI enforced via TypeScript prop +
  `EmailAccessibilityTest`).

### Reliability
- `verify-email-build-deterministic` green on 3 consecutive PRs before
  Phase 1 GATE.
- `EmailEngineProperties` validated at startup.
- `email.templates.loaded{engine}` matches expected.
- `email.render.error` = 0 over 72h staging + 14d prod soak.

### Security
- No `th:utext` (CI).
- Sentinel fuzz test passes (1000 random contexts, 0 leaks).
- `EMAIL_ENGINE_FLIPPED` audit event on every flip; chain integrity
  green.
- Baseline files contain no PII (one-shot CI on Phase 0 commit).
- Phase 4 line-diff audit confirms zero changes to consent / HMAC /
  8-header enforcement paths.

### Performance
- `./gradlew compileEmailTemplates` wall time ≤ 1.5× pre-migration
  baseline.
- Largest compiled template ≤ 80 KB.
- 90th-percentile compiled size ≤ MJML baseline × 1.2.
- Build heap peak ≤ 2× baseline.

### Observability
- `email.send.engine`, `email.render.error` (extended with `engine`+`locale` tags),
  `email.templates.loaded`, `email.engine.parity.divergence` (dual mode)
  metrics live + dashboarded.
- Bounce/complaint dashboard annotated with migration timeline.
- Per-template bounce-rate +1pp/24h alert defined.
- `email-migration-soak-status` panel exists; 14-day green required
  for Phase 4.

### Operational
- Per-template engine override deployable + tested in staging gameday.
- `email-engine-cutover.md` runbook exists; Kirill dry-runs end-to-end
  on staging before prod cutover.
- Dependabot MJML alerts auto-closed or dismissed with documented
  reason.
- npm proxy decision documented in ADR (defer-OK acknowledged).

### Testing (CI gates)
- `MjmlVsReactEmailSemanticDiffTest` green for all 34 templates at end
  of Phase 3; deleted Phase 4.
- `EmailTemplateRendererTest` (8 headers, parametrised) green.
- Extended `EmailTemplateRendererTest` (subject sentinel-free + preheader DOM presence) green.
- `EmailHeadDarkModeTest`, `OutlookButtonHasVmlFallbackTest` (NEW Phase 2) green.
- Existing `EmailAccessibilityTest` continues green for all migrated templates.
- `FiscalReceiptStructureTest` (NEW Wave 3.5) green.
- Thymeleaf-bridge unit + fuzz tests green.
- Negative i18n test: missing key → exception.
- `verify-email-build-deterministic`, `verify-email-no-utext`,
  `verify-email-size-cap-80kb`, `verify-email-snapshots-no-pii`,
  `verify-email-subject-no-sentinel` all merge-blocking.

### Rollback
- Surgical: `app.email.engineByTemplate.<name> = MJML` config reload.
- Wide: `app.email.engine = MJML`.
- Per-phase commits revertable.
- Gameday rehearsal recorded with deviations fed back into runbook.

---

## Estimated effort (realistic)

| Phase | Days | What |
|---|---|---|
| 0 | 2 | Audit gap-fill (plurals, format strings, Postbox HTML), ADR (image+font+npm-proxy+plural decisions), config flag scaffold, metric-tag extension on existing `email.render.error`, audit-event enum addition, soak panel, deterministic-build CI gate (3 green runs). Phase 0 shrunk by 1 day since `EmailHtmlSnapshotTest` + `EmailAccessibilityTest` + render-failure metric ALREADY EXIST. |
| 1 | 4 | Build script extension (extends current thin href-only post-process to 6 positions), Thymeleaf bridge (revised sentinel) + fuzz, `<I18n>` with args + plural test, pilot 3 templates (otp-login + booking-confirmed + reminder-1h), GATE with 84 data points + 2-eyes signoff |
| 2 | 2 | Shared components in-repo (incl. `<Preheader>` mirroring existing `<mj-preview>` + CID-with-fallback `<Img>`), head + button tests |
| 3 | 7-9 | 34 templates in 6 waves; per-wave CI gates; receipts on hold; existing `EmailAccessibilityTest` matrix extended automatically |
| 3-cutover | 1 | Gameday rehearsal on staging + isolated cutover commit + 7d prod canary |
| 4 | 1 | Retire MJML (after 14d automated soak green) |
| 5 | 3-4 | qleex-web shared package (`tokens.ts` initial) |
| 6 | 2 | E2E verification + send-a-real-email matrix + synthetic-send cron |
| **Total active dev** | **22-25 days** | Solo engineer |
| **Plus soak windows** | **72h staging + 7d prod canary + 14d before Phase 4** | Passive |

Pre-launch timing impact:
- Phase 0 + Phase 1 GATE must complete BEFORE §11.5 Phase D dry-run.
  That's ~7 days of active work — fits the window.
- Phases 2-3 run in parallel with §11.5 operator phases D-E (which are
  people-blocked: tofu apply, DPIA signatures, Postbox quota, content
  approval).
- Phase 3 cutover ships isolated; coordinated with §11.5 Phase E
  prod canary (don't cutover the same day a campaign canary runs).
- Phase 4 may land after §11.5 launch — acceptable; per-template
  rollback is the safety.

---

## Risks & rollback

| Risk | Mitigation |
|---|---|
| React render non-determinism | Phase 1 deterministic-build CI gate green on 3 PRs; pin React `useId` prefix; no `Date.now()` or random in components |
| Sentinel HTML escaping / context corruption | HTML-comment sentinel for text positions; underscore form for attr/style/URL/CSS/MSO; fuzz test 1000 contexts |
| Subject + preheader rendered as `__TH_...__` literal | Subject path verified via Phase 0 audit (uses `MessageSource.getMessage(...)` at `EmailTemplateRenderer.kt:61` — never traverses React); extended `EmailTemplateRendererTest` blocks merge on subject sentinel residue |
| RU plurals render grammatically wrong | `<I18n args={...}>` extended; plural test on `reminder-1h`; pilot includes plural surface |
| Image broken in Yandex Mail / Mail.ru (default images-off) | CID for brand-critical (logo, mark); hosted with alt; `static.qleex.com` DKIM-aligned; Phase 1 GATE tests images-off explicitly |
| Cyrillic font fallback weak in Outlook | `tokens.ts` enumerates 4-font fallback stack; MSO override forces Arial |
| Outlook MSO renderer regression | Phase 1 GATE manual; `OutlookButtonHasVmlFallbackTest` catches button-VML drops; off-ramp if parity fails |
| Yandex Postbox link-rewriting breaks on react-email HTML | Phase 0 Postbox API docs verify; Phase 6.4 real-campaign test on staging before prod |
| npm public registry blocked from RU CI | Acknowledge in ADR risk register; defer Verdaccio stand-up as separate plan |
| GitHub-hosted runners blocked from RU | Acknowledge; self-hosted YC runner is separate plan |
| Migration introduces invariant regression | `EmailTemplateRendererTest` + 8-header CI gate blocks merge |
| `campaign-body` migration invalidates §11.5 2-operator approval | Re-approve migrated HTML or exclude from Wave 3.4 |
| Receipt fiscal-data regression while payments=OFF | `FiscalReceiptStructureTest` + per-template override holds receipts on MJML until 30d post-payments-flip |
| Single template breaks in prod after cutover | Per-template `engineByTemplate = MJML` flip via config reload; MJML output on disk through Phase 4 soak |
| `juice + react-email` double-inline | Empirical Phase 1 test; drop juice if redundant |
| Effort slips into §11.5 critical path | Phase 1 GATE off-ramp; Phases 2-3 parallel with operator ops |
| Phase 5 shared-package outage blocks both repos | Git submodule SHA-pin; vendored fallback in each repo |
| Soak gate forgotten (calendar-based, not automated) | `email-migration-soak-status` Grafana panel; Phase 4 PR requires panel screenshot |

---

## Out of scope (explicit)

- Switching email provider (stays Yandex Postbox).
- Adding Open/Click tracking for marketing (TRANSACTIONAL_UNTRACKED
  per §11.5 Phase B).
- AMP for Email.
- BIMI VMC publication.
- Litmus / EmailOnAcid / Mailosaur subscriptions.
- Puppeteer visual-regression screenshots.
- Welcome-series multi-step orchestration.
- Calendar-invite `.ics` attachments.
- npm proxy stand-up (Verdaccio / Yandex Artifact Registry) — separate plan.
- Self-hosted CI runner on Yandex Cloud — separate plan.
- Backfilling i18n keys for orphan templates — separate plan.
- Maizzle / other alternative engines — rejected 2026-05-17.
- Migrating qleex-web to use email components beyond `tokens.ts` —
  separate plan post-Phase 5.

---

## Top-3 non-negotiable guardrails

1. **Parallel pipelines + engine flag throughout Phases 1-3.** MJML
   and react-email outputs both on disk. Per-template override allows
   surgical rollback without code change. No atomic delete of MJML
   before 14-day automated-soak green.

2. **Determinism + sentinel fuzz pre-conditions to Phase 1 GATE.**
   `verify-email-build-deterministic` green on 3 consecutive PRs.
   Thymeleaf bridge fuzz-tested (1000 random contexts, zero leaks).
   These are not nice-to-haves; without them the semantic-diff test
   is theatre.

3. **RU-market Phase 1 GATE is real.** 3 pilot templates × 7 clients
   (Yandex Mail web + iOS, Mail.ru, Outlook 2019, Gmail, iOS Mail,
   Apple Mail) × 2 locales × 2 image-toggles = 84 data points.
   Two-eyes signoff (Kirill + Claude pair-review).
   Image strategy (CID brand, hosted hero) validated empirically with
   images-off. Plurals validated via `reminder-1h`. If parity fails
   on Outlook MSO or Yandex Mail → dismiss CVEs (`not_used`), keep
   MJML, defer post-launch.

---

## Plan-mutation protocol

- Each batch closed by a separate commit + verification.
- If Phase 1 GATE fails: off-ramp triggered, ADR updated, CVEs
  dismissed, Phase 0 artefacts retained.
- If a wave CI gate fails: investigate root cause, do NOT relax
  assertions; per-template override allows shipping the wave without
  the failing template; failing template stays on MJML until rewritten.
- If a template stays on MJML for 30+ days post-cutover: product
  decision (rewrite or kill).
- If §11.5 ops timeline conflicts: Phase 3 waves can pause; per-template
  overrides keep migrated templates live; Phase 4 delete waits
  regardless.
- ADR re-revision on any significant deviation; commit signed.

---

## Open questions for Kirill before Phase 0 starts

(Reviewer-flagged + audit-discovered; answer informs ADR.)

1. **Image hosting**: current is hosted-only at
   `https://qleex.com/email-assets/qleex-logo-violet.png`. ADR Option A
   (recommended) — ADD CID logo alongside hosted; keep `qleex.com/email-assets/`
   for hero images. ADR Option B — stand up `static.qleex.com` with
   DKIM-aligned reverse DNS. Which do you prefer?
2. **Outlook 2019 Windows VM access**: do you have one ready? If not,
   provision before Phase 0 (free MS testing VM works).
3. **Yandex Mail + Mail.ru test inboxes**: created and accessible for
   the migration window?
4. **§11.5 Phase D date**: drives whole sequencing. If <7 days away,
   Phase 0 + Phase 1 GATE may not fit cleanly. Phase 0 was reduced to
   2 days (less scaffolding needed than v3 thought), so total Phase 0
   + Phase 1 = ~6 days.
5. **Second pair of eyes for Phase 1 GATE**: any engineer available
   for the 84-data-point review, or is Claude pair-review the second
   eye? Schedule before Phase 0.
6. **npm proxy decision**: defer to separate plan (recommended) or
   include in this migration?

These can be answered post-approval; flag at Phase 0 start.
