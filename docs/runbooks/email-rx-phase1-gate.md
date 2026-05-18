# Phase 1.5 GATE — react-email pilots cross-client check

> **Status**: PENDING — Kirill to fill.
> **Pilots**: `otp-login`, `booking-confirmed`, `reminder-1h`.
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

3. To verify a real send (recommended after browser preview passes): trigger an OTP / booking-confirmed / reminder-1h to a test inbox per client below. The send path uses the same engine flag.

### Test matrix

For EACH (template × locale) cell run through the 7-client rubric. Mark ✓ / ⚠ / ✗ per cell. Notes column for any visual deviation.

#### otp-login / ru

| # | Client | Visual fidelity | Cyrillic kerning | Dark mode | Images blocked OFF→ON | Notes |
|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0, MSO renderer) | _ | _ | _ | _ | |
| 5 | Gmail web (P1) | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | |

#### otp-login / en

| # | Client | Visual fidelity | Latin kerning | Dark mode | Images blocked OFF→ON | Notes |
|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0, MSO renderer) | _ | _ | _ | _ | |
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
| 4 | Outlook 2019/2021 Win desktop (P0) | _ | _ | _ | _ | _ | |
| 5 | Gmail web (P1) | _ | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | _ | |

#### booking-confirmed / en

(same shape as RU)

#### reminder-1h / ru

| # | Client | Visual fidelity | Cyrillic kerning | Dark mode | Images blocked OFF→ON | Violet-heading urgency | Notes |
|---|---|---|---|---|---|---|---|
| 1 | Yandex Mail web (P0) | _ | _ | _ | _ | _ | |
| 2 | Yandex Mail iOS (P0) | _ | _ | _ | _ | _ | |
| 3 | Mail.ru web (P0) | _ | _ | _ | _ | _ | |
| 4 | Outlook 2019/2021 Win desktop (P0) | _ | _ | _ | _ | _ | |
| 5 | Gmail web (P1) | _ | _ | _ | _ | _ | |
| 6 | iOS Mail latest (P1) | _ | _ | _ | _ | _ | |
| 7 | Apple Mail desktop dark (P2) | _ | _ | _ | _ | _ | |

#### reminder-1h / en

(same shape as RU)

### Rubric

- **Visual fidelity** — overall layout (header logo, card structure, CTA button shape, footer alignment) recognisable as Qleex; no broken tables, no overflowing content.
- **Cyrillic / Latin kerning** — font fallback chain produces readable text; no broken glyphs; Outlook 2019 uses Arial via MSO override (verify text doesn't look like default Times).
- **Dark mode** — switching to OS dark mode flips the surface colors per the @media block. Brand violet stays violet (not auto-darkened); text contrast remains ≥ 4.5:1.
- **Images blocked OFF→ON** — Yandex Mail / Mail.ru default to "images blocked for new senders." Verify the brand logo's alt text is visible when blocked AND that the layout doesn't collapse without the logo. After "show images" toggled ON, logo loads. (Per ADR Image Strategy: CID fallback is a Phase 2 follow-up; for now Phase 1.5 documents the images-blocked state as the gating data point.)
- **Payment-note conditional** (booking-confirmed only) — flip `app.payments.enabled` true/false and resend; assert ONE of the two payment-note lines appears, not both.
- **Violet-heading urgency** (reminder-1h only) — heading renders in `#7C3AED`, distinct from booking-confirmed's dark-grey heading.

### Image strategy validation (ADR §Image strategy)

Per ADR 0012 the brand logo is hosted at `https://qleex.com/email-assets/qleex-logo-violet.png`. With images blocked:
- Yandex Mail web: shows alt text "Qleex" — VERIFY layout doesn't collapse around the missing logo.
- Outlook 2019: same as above.
- Gmail: same.

If image-blocked state breaks layout in any P0 client → escalate. CID fallback was deferred to Phase 2 per ADR § CID wiring prerequisite; if the GATE finds the broken-icon visual unacceptable, advance Phase 2 ahead of the rest.

---

## GATE decision

After completing the matrix above, fill in:

**Result**: ☐ PASS / ☐ FAIL / ☐ PARTIAL

**Failure mode (if FAIL)**: ☐ Outlook 2019 layout broken / ☐ Yandex Mail unreadable / ☐ Dark-mode breaks / ☐ Cyrillic font fallback weak / ☐ Image-blocked layout collapses / ☐ Other

**Decision**:
- ✅ PASS → proceed to Phase 2 (extract `_components/` → `@qleex/email-components`)
- ❌ FAIL → invoke ADR § Off-ramp:
  1. Dismiss Dependabot alerts #2 + #3 via GitHub UI with reason `not_used` (text: "Build-time only; `minify: false`; controlled MJML inputs. See `docs/adr/0012-react-email-migration.md` § Off-ramp.")
  2. Update ADR `Status:` to `Superseded (Phase 1 GATE failure: <mode>)`.
  3. Roll the engine flag back to `MJML` for the pilots; `templates/email-rx/` files stay on disk (cheap to keep; useful future-reference artefact).
  4. Migration deferred to post-launch.

**Signed off**: ☐ Kirill / ☐ (second reviewer if available)

**Date**: __________

---

## Known limitations going into the GATE

Documented in advance so they're not surprises during the manual check:

1. **No `<v:roundrect>` for Outlook 2019 button** — react-email's `<Button>` uses `mso-padding-alt` + hidden spacer instead. Result is a styled rectangular anchor (no rounded corners) in Outlook 2019 Windows. Documented in ADR § known limitations; the GATE judges whether this is acceptable.

2. **Plural rendering** — per `docs/email-migration-baseline.md` § 5, the codebase pre-formats Russian plurals server-side (Kotlin if-else on locale) before passing into the template context. Phase 1.4 pilots don't exercise the plural path (no `reminder-1h` plural keys today). If GATE finds future plural-rich templates problematic, the `<I18n args=>` extension was scoped but not implemented in Phase 1.

3. **HTML doctype** — react-email emits `XHTML 1.0 Transitional` (MJML emits HTML5). Both work in every mail client; the validator's `doctype-html` rule is disabled per ADR.

4. **Hidden Preview div under `<html>` not `<body>`** — react-email's intentional structure for inbox preview pane. Validator rule `element-permitted-content` disabled per ADR.
