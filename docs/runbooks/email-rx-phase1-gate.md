# Phase 1.5 GATE — react-email pilots cross-client check

> **Status**: PENDING — Kirill to fill.
> **Pilots**: `otp-login`, `booking-confirmed`, `reminder-24h`.
> **Plan**: [`docs/plans/react-email-migration.md`](../plans/react-email-migration.md) § Phase 1.5.
> **ADR**: [`docs/adr/0012-react-email-migration.md`](../adr/0012-react-email-migration.md) § Off-ramp.

This is the manual cross-client validation that decides whether Phase 2+ proceeds OR the off-ramp triggers (dismiss CVEs, keep MJML, defer post-launch).

---

## What's already auto-checked (no manual work)

`ReactEmailPhase1GateTest` (run on every PR + every `./gradlew test`) covers ≈ 25 structural invariants per (template × locale) cell — 150 assertions across all 6 pilot cells. Green means:

- DOCTYPE + `<html lang>` + charset + viewport + color-scheme meta + apple-disable-reformatting meta — all present.
- Dark-mode `@media (prefers-color-scheme: dark)` block + 5 brand-class hooks (`qleex-bg`, `qleex-card`, `qleex-text`, `qleex-mute`, `qleex-footer-bg`).
- MSO directives (`mso-line-height-rule`, `mso-padding-alt` on CTA templates).
- Hidden preheader `<div display:none>` with the preview text.
- 8 compliance headers + RFC 8058 List-Unsubscribe URL + mailto + `List-Unsubscribe-Post: List-Unsubscribe=One-Click`.
- Every `<img>` has non-empty `alt`; every src starts with `https://qleex.com/` or `cid:`.
- Footer container (`qleex-footer-bg`) + resolved `manageUrl` link present.
- Security: zero `<script>`, zero event handlers (`onclick`/`onerror`/etc.), zero external font CDN URLs.
- Sentinel cleanliness: no `__TH_`, no `<!--TH:`, no `data-th-*`, no `THYMELEAF:`, no `<th-block`.
- Accessibility: `role="presentation"` on layout tables.
- HTML body ≤ 80 KB.
- Zero React Fragment hydration markers (`<!-- -->`).

**If `ReactEmailPhase1GateTest` is RED, do NOT start the manual matrix below — fix the structural issue first.**

---

## What's left for human cross-client review

The 84-data-point matrix (3 templates × 7 mail clients × 2 locales × 2 image toggles). Each cell is a yes/no visual check. Open the rendered email in the target client and verify each rubric item below.

### Pre-flight

1. Start the backend with REACT_EMAIL forced for the pilots:

   ```bash
   bash deploy/scripts/preview-rx-pilots.sh
   ```

   The script (Phase 1.5c) sets `app.email.engine-by-template.<pilot>=react_email` for the 3 pilots and prints the 6 preview URLs.

2. For each (template × locale), open the preview at:

   ```
   http://localhost:8080/api/v1/admin/email-preview/<template>?locale=<ru|en>&role=client
   ```

3. To verify a real send (recommended after browser preview passes): trigger an OTP / booking-confirmed / reminder-24h to a test inbox per client below. The send path uses the same engine flag.

### Two-stage execution (2026-05-22 amendment)

Mac is the primary dev machine now. Outlook 2019/2021 Windows MSO renderer can't run natively on Mac — Kirill will hit row 4 of every matrix block from the secondary Windows PC in a follow-up pass. The runbook keeps Outlook in the matrix for that second pass.

- **Stage 1 — Mac (rows 1, 2, 3, 5, 6, 7)**: Yandex Mail (web + iOS), Mail.ru web, Gmail web, iOS Mail, Apple Mail desktop dark. Done from this machine in the current session. Intermediate sign-off in the "Stage 1 GATE decision" block below.
- **Stage 2 — Windows PC (row 4 only)**: Outlook 2019/2021 desktop MSO renderer. Done from the Windows PC after Stage 1 is green. Final sign-off in the "Stage 2 GATE decision" block.

Phase 2+ proceeds only after **both** stages are green. If Stage 1 fails on a P0 client, the off-ramp triggers without waiting for Stage 2.

### Test matrix

For EACH (template × locale) cell run through the 7-client rubric. Mark ✓ / ⚠ / ✗ per cell. Rows tagged `[Stage 2 — PC-2]` are intentionally skipped on Mac and filled in from the Windows PC later. Notes column for any visual deviation.

#### otp-login / ru

| # | Client | Visual fidelity | Cyrillic kerning | Dark mode | Images blocked OFF→ON | Notes |
|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0, MSO renderer) `[Stage 2 — PC-2]` | — | — | — | — | Filled from Windows PC |
| 5 | Gmail web (P1) | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | |

#### otp-login / en

| # | Client | Visual fidelity | Latin kerning | Dark mode | Images blocked OFF→ON | Notes |
|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0, MSO renderer) `[Stage 2 — PC-2]` | — | — | — | — | Filled from Windows PC |
| 5 | Gmail web (P1) | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | |

#### booking-confirmed / ru

Same 7-row matrix. **Extra**: assert Show/Hide conditional fires correctly when `paymentsEnabled` is toggled (test both true and false via the per-template override `app.email.engine-by-template.booking-confirmed=react_email` + `app.payments.enabled` flip).

| # | Client | Visual fidelity | Cyrillic kerning | Dark mode | Images blocked OFF→ON | Payment-note conditional | Notes |
|---|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0) `[Stage 2 — PC-2]` | — | — | — | — | — | Filled from Windows PC |
| 5 | Gmail web (P1) | _ | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | _ | |

#### booking-confirmed / en

(same shape as RU)

#### reminder-24h / ru

| # | Client | Visual fidelity | Cyrillic kerning | Dark mode | Images blocked OFF→ON | 24h friendly-but-formal tone | Notes |
|---|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0) `[Stage 2 — PC-2]` | — | — | — | — | — | Filled from Windows PC |
| 5 | Gmail web (P1) | _ | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | _ | |

#### reminder-24h / en

(same shape as RU)

### Rubric

- **Visual fidelity** — overall layout (header logo, card structure, CTA button shape, footer alignment) recognisable as Qleex; no broken tables, no overflowing content.
- **Cyrillic / Latin kerning** — font fallback chain produces readable text; no broken glyphs; Outlook 2019 uses Arial via MSO override (verify text doesn't look like default Times).
- **Dark mode** — switching to OS dark mode flips the surface colors per the @media block. Brand violet stays violet (not auto-darkened); text contrast remains ≥ 4.5:1.
- **Images blocked OFF→ON** — Yandex Mail / Mail.ru default to "images blocked for new senders." Verify the brand logo's alt text is visible when blocked AND that the layout doesn't collapse without the logo. After "show images" toggled ON, logo loads. (Per ADR Image Strategy: CID fallback is a Phase 2 follow-up; for now Phase 1.5 documents the images-blocked state as the gating data point.)
- **Payment-note conditional** (booking-confirmed only) — flip `app.payments.enabled` true/false and resend; assert ONE of the two payment-note lines appears, not both.
- **24h friendly-but-formal tone** (reminder-24h only) — heading "До встречи — 24 часа" reads as warm and welcoming, never urgent or casual. Copy uses "бронь" (not "приём" / "запись") and mentions "24 часа" explicitly so the reader knows the timing without reading the date.

### Image strategy validation (ADR §Image strategy)

Per ADR 0012 the brand logo is hosted at `https://qleex.com/email-assets/qleex-logo-violet.png`. With images blocked:
- Yandex Mail web: shows alt text "Qleex" — VERIFY layout doesn't collapse around the missing logo.
- Outlook 2019: same as above.
- Gmail: same.

If image-blocked state breaks layout in any P0 client → escalate. CID fallback was deferred to Phase 2 per ADR § CID wiring prerequisite; if the GATE finds the broken-icon visual unacceptable, advance Phase 2 ahead of the rest.

---

## Stage 1 GATE decision (Mac — rows 1, 2, 3, 5, 6, 7)

After completing rows 1, 2, 3, 5, 6, 7 of every (template × locale) block, fill in:

**Result**: ☐ PASS / ☐ FAIL / ☐ PARTIAL

**Failure mode (if FAIL)**: ☐ Yandex Mail unreadable / ☐ Mail.ru layout breaks / ☐ Gmail strips required styles / ☐ Apple Mail dark-mode breaks / ☐ Cyrillic font fallback weak / ☐ Image-blocked layout collapses / ☐ Other

**Decision**:
- ✅ PASS → unlock Stage 2 (Kirill runs Outlook 2019/2021 rows from Windows PC). Phase 2 extract does NOT start until Stage 2 is also green.
- ❌ FAIL → invoke ADR § Off-ramp immediately (do not wait for Stage 2):
  1. Dismiss Dependabot alerts #2 + #3 via GitHub UI with reason `not_used` (text: "Build-time only; `minify: false`; controlled MJML inputs. See `docs/adr/0012-react-email-migration.md` § Off-ramp.")
  2. Update ADR `Status:` to `Superseded (Phase 1 GATE failure: <mode>)`.
  3. Roll the engine flag back to `MJML` for the pilots; `templates/email-rx/` files stay on disk (cheap to keep; useful future-reference artefact).
  4. Migration deferred to post-launch.

**Signed off (Stage 1)**: ☐ Kirill

**Date**: __________

---

## Stage 2 GATE decision (Windows PC — row 4: Outlook 2019/2021 MSO)

After Stage 1 is green AND Kirill has filled row 4 of every (template × locale) block from the Windows PC:

**Result**: ☐ PASS / ☐ FAIL / ☐ PARTIAL

**Failure mode (if FAIL)**: ☐ Outlook 2019 button shape unacceptable (no `<v:roundrect>`) / ☐ Outlook 2019 layout broken / ☐ Cyrillic via MSO Arial override looks wrong / ☐ Dark-mode flips badly / ☐ Other

**Decision**:
- ✅ PASS → proceed to Phase 2 (extract `_components/` → `@qleex/email-components`).
- ⚠ PARTIAL → document the specific Outlook deviation in ADR § known limitations and proceed (acceptable for B2C Russian beauty market where Outlook desktop population is <1%).
- ❌ FAIL → invoke ADR § Off-ramp (same steps as Stage 1 failure).

**Signed off (Stage 2)**: ☐ Kirill

**Date**: __________

---

## Known limitations going into the GATE

Documented in advance so they're not surprises during the manual check:

1. **No `<v:roundrect>` for Outlook 2019 button** — react-email's `<Button>` uses `mso-padding-alt` + hidden spacer instead. Result is a styled rectangular anchor (no rounded corners) in Outlook 2019 Windows. Documented in ADR § known limitations; the GATE judges whether this is acceptable.

2. **Plural rendering** — per `docs/email-migration-baseline.md` § 5, the codebase pre-formats Russian plurals server-side (Kotlin if-else on locale) before passing into the template context. Phase 1.4 pilots don't exercise the plural path (no `reminder-24h` plural keys today). If GATE finds future plural-rich templates problematic, the `<I18n args=>` extension was scoped but not implemented in Phase 1.

3. **HTML doctype** — react-email emits `XHTML 1.0 Transitional` (MJML emits HTML5). Both work in every mail client; the validator's `doctype-html` rule is disabled per ADR.

4. **Hidden Preview div under `<html>` not `<body>`** — react-email's intentional structure for inbox preview pane. Validator rule `element-permitted-content` disabled per ADR.
