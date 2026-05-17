# Email Campaigns — Marketing Content Review Runbook

**Owner:** marketing (Operator A — author) + ops/admin (Operator B — approver)
**Surface:** Admin UI → Email Campaigns → Schedule
**Master flag:** `app.email.campaigns.enabled` (env `EMAIL_CAMPAIGNS_ENABLED`)
**Legal basis:** `docs/legal/dpia-email-campaigns.md` § 7 (two-operator rule)
**Enforcement model:** organisational (procedural) — see "Status of technical enforcement" below for what is + isn't backed by code today.

---

## Why this exists

Marketing e-mail is the **highest-risk outbound surface** the platform
has:

- A spammy template can cost the sender reputation that took months to
  build (auto-pause threshold = 2 % bounce / 0.1 % complaint; recovery
  is days, not minutes).
- An unconsented send is a **38-ФЗ ст.18** + **152-ФЗ ст.15** violation
  with up to 500 000 ₽ per-violation fine (КоАП 14.3 ч.1, ст.13.11).
- A phishing-style template damages user trust in the brand for
  months.

Therefore: **no marketing campaign goes out under a single pair of
eyes.** Every campaign requires two distinct ADMIN-role operators —
one author, one approver — and the approver MUST run through the
10-point checklist below.

This document is the procedure both operators follow.

---

## Status of technical enforcement (read this first)

What is enforced by code TODAY:

| Control | How |
|---|---|
| Only ADMIN role can create / schedule / pause campaigns | `@PreAuthorize("hasRole('ADMIN')")` on `EmailCampaignAdminController` |
| Master kill-switch | `app.email.campaigns.enabled` — entire surface 404s when OFF |
| Consent gate on each send | `MarketingConsentGate.mayReceiveCampaign(userId)` in `EmailCampaignBatchProcessor.processSend` |
| Suppression list per send | `EmailSuppressionService.isSuppressed(email)` in same path |
| Audit trail | `EMAIL_CAMPAIGN_CREATED` / `_DRAFT_UPDATED` / `_DELETED` / `_SCHEDULED` / `_CANCELLED` / `_PAUSED` / `_RESUMED` / `_AUTO_PAUSED` / `_COMPLETED` — append-only, hash-chained (V25). Each row records `actor_id`. |
| Audience preview (sample of masked e-mails) | `POST /api/v1/admin/email-campaigns/{id}/preview` |
| Image-host allowlist | `CampaignBodySanitizer.sanitize()` runs at send time and strips `<img>` tags whose host is not in `EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS` |
| Auto-pause on bounce / complaint excess | `EmailCampaignAutoPauseService` |

What is **NOT** enforced by code today (organisational only):

| Control | Current state | Why it's still safe |
|---|---|---|
| Two distinct operators (A ≠ B) | No `approved_by_user_id` column; `/schedule` accepts a campaign from any ADMIN, including its creator | Audit trail names both `EMAIL_CAMPAIGN_CREATED` actor + `EMAIL_CAMPAIGN_SCHEDULED` actor — divergence detectable post-hoc. Run the SQL query in "Auditing the rule" below weekly. |
| Approval audit event | `EMAIL_CAMPAIGN_SCHEDULED` serves as the de-facto approval event; no dedicated `EMAIL_CAMPAIGN_REVIEW_APPROVED` | The schedule action is logged with the approver's user id; that satisfies the audit requirement. |
| Checklist-version enforcement | Operators read this file by trust; no API rejection on stale-checklist | Versioning lives in the file header + changelog; operators are expected to read both before each campaign. |

Future technical enforcement (planned, see "Hardening roadmap" at the
bottom): adds `approved_by_user_id` column + `/approve` + `/reject`
endpoints + dedicated audit codes + checklist-version enforcement. Until
then, the two-operator rule lives in this runbook + management
expectations.

---

## Role definitions

- **Operator A (author)** — typically a marketing role with ADMIN
  privileges. Creates the campaign draft, picks the audience, writes
  the subject + body, runs the preview, requests review.
- **Operator B (reviewer-and-scheduler)** — any other ADMIN user,
  including (and preferably) outside the marketing function. Reviews
  against the checklist below; either:
  - clicks **Schedule** in the Admin UI (= approval), OR
  - asks A to fix and re-request (= rejection — recorded in a Slack
    thread or in a comment on the campaign in the Admin UI).

**Organisational rule:** Operator A MUST NOT click **Schedule** on a
campaign they created. The next paragraph is the enforcement.

### Operator B is the one to click Schedule

The `/schedule` call's audit row (`EMAIL_CAMPAIGN_SCHEDULED`) records
the actor as `approved_by` in practice. As long as Operator B is the
one to call `/schedule`, the audit trail demonstrates the two-operator
rule was followed. If Operator A schedules their own campaign:

- Audit shows the same `actor_id` on both `EMAIL_CAMPAIGN_CREATED`
  and `EMAIL_CAMPAIGN_SCHEDULED` for that campaign.
- The SQL audit query at the bottom of this file flags the violation.
- The responsible-for-PD officer (S8) escalates per "Escalation
  triggers".

---

## The 10-point review checklist

Operator B runs through every item on every campaign. **Any single
failure → reject (ask Operator A to fix, do NOT click Schedule).**

### 1 — Audience integrity

- [ ] Call `POST /api/v1/admin/email-campaigns/{id}/preview`. Inspect
      `audienceSize` and `sampleMaskedEmails`.
- [ ] If the campaign targets a city / segment, spot-check 5 random
      sample rows to confirm they match the filter.
- [ ] **Verify the consent gate is going to be evaluated on send** —
      `MarketingConsentGate.mayReceiveCampaign(userId)` is called
      unconditionally inside `EmailCampaignBatchProcessor.processSend`;
      it returns false when consent is `DENIED` or `UNDECIDED`
      (38-ФЗ STRICT tier — default-no). Any such user is silently
      skipped with `result=consent_denied`. Sample-check via `consent_audit_log`
      (`ConsentAuditAction` enum: `INITIAL` / `UPDATE` / `REVOKE_ALL`)
      if you have a suspect user.
- [ ] **Reject** if `audienceSize > EMAIL_CAMPAIGNS_AUDIENCE_CAP` (the
      `capWarning` flag will be `true` in the preview response). The
      `/schedule` call will refuse with **409 `EMAIL_CAMPAIGN_AUDIENCE_OVER_CAP`**
      anyway, but catching it pre-approval saves the round-trip.

### 2 — Phishing-link check

- [ ] Render the template via `/api/v1/admin/email-preview/<event-type>?locale=ru&role=client`.
- [ ] All clickable links MUST point to:
  - `https://qleex.com/...` or subdomains thereof, OR
  - a known partnership domain pre-approved in writing (link the
    written approval in your review note).
- [ ] **Reject** if you see:
  - URL shorteners (`bit.ly`, `tinyurl.com`, `t.co`, etc.)
  - tracking redirector domains belonging to third parties
  - mismatched-display-text patterns: `<a href="https://evil.com">qleex.com</a>`
  - any URL containing percent-encoded unicode confusables in the host

### 3 — Image-host allowlist

- [ ] Every `<img src="...">` host MUST be in
      `EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS` (current prod default:
      `qleex.com,cdn.qleex.com`).
- [ ] `CampaignBodySanitizer.sanitize()` strips offending `<img>` tags
      at send time — so a violation here means the image silently
      disappears from the delivered email, but still catch it
      pre-approval (broken visual layout = bad UX).
- [ ] **Reject** if any third-party image (especially trackers like
      Facebook Pixel, Google Analytics beacons) is present.

### 4 — Mandatory compliance headers

- [ ] Headers of the rendered preview include all of the eight required
      headers from `EmailTemplateRenderer.REQUIRED_HEADERS`:
      `List-Unsubscribe, List-Unsubscribe-Post, Auto-Submitted,
      X-Auto-Response-Suppress, Precedence, Message-ID,
      X-Qleex-Template, X-Qleex-Locale`.
- [ ] `List-Unsubscribe-Post: List-Unsubscribe=One-Click` (RFC 8058) is
      present.
- [ ] Body contains a **visible, clickable, plain-text-readable**
      unsubscribe link (typically the footer). Not a tiny gray
      pixel-sized link — actually visible.
- [ ] Body contains the operator's **physical address**
      (per Russian advertising law + Gmail/Yahoo bulk-sender rules).
- [ ] Body contains the contact e-mail of the responsible-for-PD officer.
- [ ] **Reject** if any of the above is missing.

### 5 — 38-ФЗ ст.5 (добросовестность + достоверность)

- [ ] Claims in the campaign are factually correct and verifiable
      (no "лучший в России", "100 % гарантия" unless you can prove it).
- [ ] Pricing references are accurate to current platform state at the
      moment of approval.
- [ ] Disclaimers / asterisk-footnotes are present where claims are
      conditional ("акция действует до {date}", etc.).
- [ ] **Reject** if the content is misleading or unverifiable.

### 6 — Third-party non-involvement

- [ ] No mention of third parties without their written agreement.
- [ ] No co-branding with another company unless legal has signed off.
- [ ] **Reject** if a third-party name, logo, or trademark appears
      without supporting agreement.

### 7 — ToS / Privacy alignment

- [ ] The offer / promise in the campaign is consistent with current
      Terms of Service.
- [ ] No promises of features that aren't yet shipped or contradict
      a public ToS commitment.
- [ ] **Reject** on inconsistency — escalate to legal.

### 8 — Bot-spam pattern detection

The body MUST NOT mimic system mail:

- [ ] No phrases that imply the user's account is at risk
      ("ваш аккаунт будет заблокирован", "account suspended",
      "verification required", etc.) unless that's literally true and
      the campaign type is a security notice (which would be a
      transactional send, not a marketing one — so doesn't belong here).
- [ ] Sender display name doesn't impersonate a system role
      ("Qleex Support", "Qleex Security", "Administrator", "noreply" —
      use brand-name format like "Qleex Команда").
- [ ] **Reject** if the email looks like it could be mistaken for
      transactional mail by a hurried user.

### 9 — Subject-line hygiene

- [ ] Length ≤ 78 characters.
- [ ] No ALL-CAPS blocks longer than 6 characters.
- [ ] No multiple exclamation marks ("!!!", "?!").
- [ ] No leading emoji unless agreed brand pattern.
- [ ] No "Re:", "Fw:", "FW:" prefixes.
- [ ] **Reject** on any of the above.

### 10 — Cross-locale visual check

- [ ] Click "Preview" for RU and EN locales
      (`/api/v1/admin/email-preview/<event-type>?locale=ru` + `=en`).
- [ ] Render in Gmail web (incognito), Yandex.Mail, and a Telegram
      e-mail client preview. The layout must remain readable in all
      three.
- [ ] **Reject** if the rendering breaks in any of those three clients.

---

## Approval workflow (current, organisational)

### Operator A submits

```bash
# A creates the campaign — campaign starts in DRAFT.
TOKEN=<admin JWT>
curl -X POST 'https://qleex.com/api/v1/admin/email-campaigns' \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{
    "name": "May 2026 newsletter",
    "templateKey": "marketing-monthly-may-2026",
    "audienceFilter": "{\"city\":\"Moscow\"}",
    "scheduledAt": "2026-05-25T10:00:00Z"
  }'
# response: { "id": "<uuid>", "status": "DRAFT", "createdByUserId": "A" }

# A previews the audience (also useful for B).
curl -X POST 'https://qleex.com/api/v1/admin/email-campaigns/<id>/preview' \
  -H "Authorization: Bearer $TOKEN"
# response: { audienceSize, sampleMaskedEmails, capWarning, cap }

# A walks through the 10-point checklist themselves (sanity check).
# A pings Operator B (Slack #ops-watch, or in person) with the campaign id.
```

### Operator B reviews + schedules (or asks for a fix)

```bash
# Schedule = approval. Run this ONLY after walking through the 10-point
# checklist. The actor user-id recorded in EMAIL_CAMPAIGN_SCHEDULED
# audit row must NOT match the createdByUserId from EMAIL_CAMPAIGN_CREATED.
curl -X POST 'https://qleex.com/api/v1/admin/email-campaigns/<id>/schedule' \
  -H "Authorization: Bearer $TOKEN_B" -H 'Content-Type: application/json' \
  -d '{ "scheduledAt": "2026-05-25T10:00:00Z" }'
# response: 200, status → SCHEDULED

# Ask for a fix — no API call. Reply in Slack thread or in the campaign's
# notes field. A then updates the draft (PUT /api/v1/admin/email-campaigns/<id>)
# and re-pings B.
```

### Audit trail (current)

Each campaign generates this chain of audit events (all append-only,
hash-chained per V25):

```
EMAIL_CAMPAIGN_CREATED       actor=A    metadata={name, templateKey, scheduledAt, audienceFilter}
[optional EMAIL_CAMPAIGN_DRAFT_UPDATED  actor=A    metadata={changes}  …  repeated]
EMAIL_CAMPAIGN_SCHEDULED     actor=B    metadata={scheduledAt, audienceSize}   ← de-facto approval
[EMAIL_CAMPAIGN_PAUSED       actor=X    metadata={reason}  …  if any]
EMAIL_CAMPAIGN_COMPLETED     actor=system   metadata={sentCount, failedCount}
```

For the two-operator rule to hold, `actor` on `_CREATED` ≠ `actor` on
`_SCHEDULED`. That's the SQL audit you run.

---

## Auditing the rule (run weekly)

```sql
-- Find any campaign where the creator scheduled their own campaign
-- in the past 7 days. Output should be empty.
--
-- Schema reference: audit_events(id, actor_id, action, entity_type,
-- entity_id, metadata, ip_address, user_agent, created_at, reason,
-- request_id) — V1__init.sql.
SELECT
    cre.entity_id   AS campaign_id,
    cre.actor_id    AS created_by,
    sch.actor_id    AS scheduled_by,
    cre.created_at  AS created_at,
    sch.created_at  AS scheduled_at
FROM audit_events cre
JOIN audit_events sch
  ON sch.entity_id   = cre.entity_id
 AND sch.entity_type = 'EMAIL_CAMPAIGN'
 AND sch.action      = 'EMAIL_CAMPAIGN_SCHEDULED'
WHERE cre.action      = 'EMAIL_CAMPAIGN_CREATED'
  AND cre.entity_type = 'EMAIL_CAMPAIGN'
  AND cre.created_at >= now() - INTERVAL '7 days'
  AND cre.actor_id    = sch.actor_id;
```

Any row returned is a violation. Report to the responsible-for-PD
officer (S8) immediately.

---

## Versioning

The checklist itself is versioned. **The version string is the date of
last meaningful edit** to this file (see header + changelog).

When the checklist changes:

1. Bump the date in the changelog at the bottom of this file.
2. Operator A + B both re-read the diff before continuing.

Until technical enforcement lands (see roadmap below), version
mismatches are caught by reviewing operators agreeing to read the
file before each campaign.

---

## Escalation triggers

Operator B must escalate to:

| Trigger | Escalate to |
|---|---|
| Same-actor `_CREATED` + `_SCHEDULED` audit row (self-approval) | Responsible-for-PD officer (S8) + IS officer (S5/S6) immediately, halt campaign |
| Repeated checklist failures from the same author (≥3 in 30 days) | Marketing lead + responsible-for-PD officer |
| Suspicion of attempted consent gate bypass (e.g. audience filter contains broad-net `roles: [CLIENT,MASTER]` with no consent-segment) | Responsible-for-PD officer + IS officer immediately, halt campaign |
| Suspicion of phishing-style content (item 2 + 8 trip together) | Marketing lead + IS officer + halt campaign |
| Bounce / complaint rates rising mid-campaign | See `email-campaigns-bounce-storm.md` |

---

## Hardening roadmap (future technical enforcement)

When operational maturity warrants it, ship a migration + endpoints +
audit codes that move the two-operator rule from organisational to
technical. Scope:

| Component | Change |
|---|---|
| Migration `V56__email_campaign_approval.sql` | Add `email_campaigns.approved_by_user_id UUID NULL` + index |
| `EmailCampaignAdminController` | New `POST /{id}/approve` (records approver), `POST /{id}/reject` (records reason). `/schedule` rejects if `approved_by_user_id IS NULL` or `approved_by_user_id == created_by_user_id` |
| `ErrorCode` | Add `EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN`, `EMAIL_CAMPAIGN_NOT_APPROVED`, `EMAIL_CHECKLIST_VERSION_MISMATCH` |
| `EmailCampaignService` | Audit `EMAIL_CAMPAIGN_REVIEW_APPROVED`, `_REVIEW_REJECTED` with checklist version |
| Admin UI | Approve / Reject buttons in the campaign detail view |

Until that PR lands, this runbook IS the two-operator rule. Treat it
as a binding internal policy, not an aspiration.

---

## What this runbook does NOT cover

- **Auto-pause recovery** → `email-campaigns-bounce-storm.md`.
- **Manual pause / resume / cancel** → `email-campaigns-pause-resume.md`.
- **Audience snapshot semantics** → `email-campaigns-snapshot.md`.
- **Going from flag-OFF to flag-ON in prod** → `email-campaigns-flag-on-checklist.md`.

---

## Related

- `docs/legal/dpia-email-campaigns.md` § 7 — the legal grounding for
  the two-operator rule.
- `docs/adr/0011-marketing-consent-gate-campaign-extension.md` —
  consent gate design.
- `docs/legal/internal/S9__pd-processing-registry.md` § P-11 —
  registry entry for marketing rasylki.

---

## Changelog

| Version (date) | Changes |
|---|---|
| 2026-05-17 | Initial publication. Two-operator rule recorded as organisational. Hardening roadmap documented. Checklist v1. |
