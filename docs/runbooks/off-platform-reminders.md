# Off-platform reminders — DEFERRED design (T1.4)

> **Status: DEFERRED — not implemented.** This is the design contract for when we decide
> to send appointment reminders to *off-platform* clients (STUB / phone-only contacts a
> master logged via the walk-in / import flow). It is gated behind a flag AND a legal review.
> Do not implement the send path without ticking the §"Before enabling" checklist.

## Why deferred

On-platform clients consent to notifications at registration (the legal-acceptance gate).
An **off-platform STUB** never did — the master typed their phone. Sending them an SMS is a
cold message to a third party whose consent we do not hold. That is a **152-ФЗ + advertising-law
(ФЗ-38) exposure** and an SMS-aggregator AUP risk (unsolicited traffic → number blocked). So the
reminder *machinery* is built incrementally, but the *send* stays dark until consent + legal sign-off.

## Design (when built)

- **Channel:** SMS only (a STUB has no email / Telegram). Reuse `SmsSender` (the existing
  abstraction; prod = smsc.ru). NEVER reuse the consent-tracked email pipeline.
- **Per-contact consent, not blanket:** a new `client_contact_consent` row (master_id, client_id,
  channel=SMS, granted_at, source) captured explicitly — e.g. the client replies a keyword, or the
  master attests a paper consent with an audit basis. No row → no send. This is stricter than the
  on-platform model (which is registration-wide) because the basis is per-contact.
- **Flag:** `app.reminders.off-platform-sms.enabled` (default **false**). Master gate; a per-master
  opt-in toggle on top. Mirrors the `PHONE_AUTH_ENABLED` master-gate pattern.
- **Content:** transactional reminder only (visit date/time/master). NO marketing. An opt-out
  ("СТОП") line is mandatory; an inbound STOP writes a consent-revocation row that hard-blocks future
  sends (checked at send time, defence-in-depth like `EmailEngagementService.recordIfConsented`).
- **Scheduling:** reuse `ReminderScheduler`'s idempotent windows (24h / 1h, `reminder_*_sent_at`),
  but route off-platform recipients through a separate `OffPlatformReminderSender` so the consent +
  flag checks can't be bypassed by the on-platform path.

## CRITICAL — expiry schedulers run regardless of the flag

Per `feedback_no_gate_retention`: any `*ExpiryScheduler` / TTL-cleanup for off-platform reminder
state (consent rows, send-logs, revocations) MUST run **independently of**
`app.reminders.off-platform-sms.enabled`. Otherwise a flag-ON → flag-OFF cycle strands rows with a
TTL that never expires. Gate only the **producer** (the send path) behind the flag; never the reaper.

## Before enabling (checklist — all required)

- [ ] Legal sign-off on the per-contact consent basis (152-ФЗ + ФЗ-38) — documented, not verbal.
- [ ] SMS-aggregator contract permits transactional reminders to non-registered numbers.
- [ ] `client_contact_consent` + revocation tables shipped + migration applied.
- [ ] STOP-keyword inbound handler live + tested (revocation hard-blocks send).
- [ ] Send-time consent re-check (defence-in-depth) + audit on every send.
- [ ] Metrics + alert: `off_platform_reminder_sent`, `..._blocked_no_consent`, opt-out rate.
- [ ] Canary: one pilot master, manual review of the first batch, opt-out monitoring.

## Related

- Capture / STUB model: see [migration `V43`] + `WalkInBookingService` (T1.1).
- On-platform reminders: `ReminderScheduler`, `NotificationDispatchService`, quiet-hours runbook.
- Consent gating reference: the email-templating contract (consent-gated Open/Click).
