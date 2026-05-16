# Email Campaigns — Audience Snapshot Semantics

**Owner:** backend (notifications/campaigns module) + product
**Question this answers:** "I created a new user / they granted consent
/ they unsubscribed — will they receive the campaign?"

---

## Core invariant: snapshot at `/schedule`, not at send

When an admin clicks **Schedule**, the `EmailCampaignService.schedule`
method runs inside a `SERIALIZABLE` transaction:

1. Resolves the audience via `AudienceQueryService.resolve(spec)` — a
   SQL query against the **current** state of `users`, consent prefs,
   suppression list, and bookings tables.
2. Refuses with 422 if size > `audience_cap`.
3. Bulk-INSERTs one `email_campaign_sends` row per resolved user
   (status='PENDING') via `INSERT … SELECT FROM unnest(?::uuid[])`.
4. Flips campaign `status = SCHEDULED`, `scheduled_at = ?`,
   `audience_size = ?`.

After this commit, the audience is **frozen** — the `email_campaign_sends`
table is the authoritative worklist. The worker only pulls from this
table; it does NOT re-resolve the spec.

## What this means in practice

| Event | Will they receive? |
|---|---|
| User created AFTER `/schedule` (matches the filter) | **No** — not in the snapshot. |
| User signed up BEFORE `/schedule`, granted consent AFTER `/schedule` | **No** — the snapshot only includes users with `marketing = GRANTED` at snapshot time. |
| User in snapshot, REVOKED consent between schedule and send | **No** — worker re-checks `MarketingConsentGate.mayReceiveCampaign` per recipient. Send row flips to `CONSENT_DENIED`. |
| User in snapshot, hard-bounced ANOTHER email between schedule and send | **No** — worker re-checks `EmailSuppressionService.isSuppressed` per recipient. Send row flips to `SUPPRESSED`. |
| User in snapshot, opted out of `PROMO_CAMPAIGNS` between schedule and send | **No (eventually)** — the consent gate `mayReceiveCampaign` reflects marketing consent only, NOT category opt-outs. The worker's per-recipient suppression-list check catches a user whose unsubscribe click landed on `email_suppression`. Per-category opt-outs (`notification_category_opt_outs.PROMO_CAMPAIGNS`) are checked at audience resolution but NOT re-checked by the worker — known gap, see "Known caveats". |
| User in snapshot, DELETED their account between schedule and send | **No** — worker looks up the user; if `userRepository.findById` returns empty, send row flips to `SUPPRESSED`. |

## Why snapshot-at-schedule, not snapshot-at-send

| Decision | Rationale |
|---|---|
| Snapshot at `/schedule` | Operator gets a deterministic preview count (matches what `/preview` returned). The "audience_size" displayed in the UI doesn't drift while the campaign runs. |
| Per-recipient re-check at send | Catches consent revocation + new bounces between schedule and send. Without this, a campaign scheduled at 9 AM and starting send at 10 AM could re-send to a user who unsubscribed at 9:30. |

The trade-off: a user who **becomes eligible** between schedule and send
(e.g. just granted consent) is NOT included. Marketing accepts this —
the next campaign will pick them up. **Auto-add mid-flight is
intentionally NOT a feature.**

## Operator FAQ

**Q: I scheduled a campaign but a new user signed up and matched the
filter. Can I add them?**

A: No. Create a tiny follow-up campaign with the same content but
filtered to "registered after [the original campaign's scheduled_at]".

**Q: User says they didn't receive the campaign but they're in the
audience filter.**

A: Check `email_campaign_sends` for their row:
```sql
SELECT s.status, s.attempt_count, s.last_error, s.sent_at, s.failed_at
  FROM email_campaign_sends s
  JOIN users u ON u.id = s.user_id
 WHERE s.campaign_id = '<uuid>'
   AND u.id = '<user-uuid>';
```

Status meaning:
- `PENDING`        → worker hasn't reached them yet, or campaign paused.
- `SENT`           → email shipped, check `notification_deliveries` for
                     bounce status (Postbox webhook may have flipped to
                     FAILED post-send).
- `SUPPRESSED`     → user was on the suppression list at send time, or
                     had no verified EMAIL identity.
- `CONSENT_DENIED` → user revoked marketing consent between schedule
                     and send.
- `FAILED`         → max retries exhausted or permanent failure.

**Q: We auto-paused, fixed the issue, and resumed. Will the worker
re-send to users it already sent to?**

A: No. The status enum is strictly forward (`PENDING → SENT/FAILED/
SUPPRESSED/CONSENT_DENIED`), and the worker idempotently skips any row
not in `PENDING`. The `UNIQUE(campaign_id, user_id)` constraint on the
table is a second layer of defence.

## Known caveats

1. **Per-category opt-outs not re-checked at send time.** If a user
   opted out of `PROMO_CAMPAIGNS` after `/schedule` but before send,
   they will still receive UNLESS their unsubscribe action also wrote
   to `email_suppression` (which it does for one-click unsubscribe via
   the `List-Unsubscribe-Post` header). Manual settings-page opt-outs
   that write to `notification_category_opt_outs` only do NOT propagate.
   This is a corner case worth fixing post-flag-on if it materialises;
   for now, document and move on.
2. **Bookings-based filters (`hasBookings`, `lastBookingAfter`,
   `totalBookingsMin`) are evaluated at snapshot time only.** A user
   who completes a booking 1ms after `/schedule` is NOT added to the
   campaign — by design.

## Schema reference

- `email_campaigns` — one row per campaign, lifecycle state.
- `email_campaign_sends` — one row per (campaign, user) — the
  authoritative worklist + audit. UNIQUE(campaign_id, user_id).
- `notification_deliveries.campaign_id` (B3c) — per-send link from
  delivery row back to campaign. Webhook hooks use this for auto-pause
  routing.

## Related

- `email-campaigns-pause-resume.md` — ops controls.
- `email-campaigns-bounce-storm.md` — auto-pause behaviour.
