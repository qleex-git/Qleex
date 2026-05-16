# 0011. `MarketingConsentGate.mayReceiveCampaign` — extension via method,
not new `DomainEventType`

Date: 2026-05-17
Status: Accepted

## Context

PR-§11.5 (admin email-marketing campaigns) needs a consent check at
send time: "may this user receive a campaign email?" The existing
`MarketingConsentGate.shouldSend(userId, eventType: DomainEventType)`
covers the marketing-stream surface for `DomainEventType` values
(`REBOOK_REMINDER`, `DAILY_SUMMARY`, `BIRTHDAY_GREETING`,
`AFTERCARE_SENT`, `ABANDONED_BOOKING_RECOVERY`). Two approaches were
on the table:

### Option A — new `DomainEventType.EMAIL_CAMPAIGN_SEND`

Add a sixth marketing event type to `DomainEventType`. Reuse
`shouldSend(userId, EMAIL_CAMPAIGN_SEND)` as-is. The wiring guard test
(`MarketingCategoryWiringTest`) automatically picks it up via the
`size == 6` invariant.

Pros:
- One code path through the gate.
- Audit-log `event_type` column already carries `DomainEventType` —
  campaigns slot in alongside.

Cons:
- `DomainEventType` is the outbox-event taxonomy. Outbox events
  trigger handler invocations via the dispatcher. Campaigns are
  admin-driven, NOT event-driven — they bypass the outbox entirely
  (sends are populated via `email_campaign_sends`, not
  `outbox_events`). Adding an outbox-shape DomainEventType for
  something that never enters the outbox is semantic abuse.
- Every consumer of `DomainEventType.values()` would need to handle
  the new value: outbox dispatcher, retention scheduler, content
  builders, etc. Many of those don't apply to campaigns.
- The handler-registry tests pin "every DomainEventType has a
  registered handler" — campaigns don't have a per-event handler
  (the worker picks from a different table).

### Option B — new method `mayReceiveCampaign(userId): Boolean`

Add a dedicated method on `MarketingConsentGate`:
```kotlin
fun mayReceiveCampaign(userId: UUID): Boolean
```

The implementation reuses the existing strict-opt-in logic (GRANTED
only; UNDECIDED + DENIED both block under 38-ФЗ default-no for the
STRICT tier). The wiring-guard test gets an explicit "campaign-
special" exception alongside the size-5 invariant.

Pros:
- Campaigns stay outside the `DomainEventType` taxonomy. Their event-
  type-equivalent is a worker constant (`EmailCampaignBatchProcessor.
  CAMPAIGN_EVENT_TYPE = "EMAIL_CAMPAIGN_SEND"`) — a string in the
  `notification_deliveries.event_type` column, not an enum.
- The OPERATIONAL tier in `shouldSend` doesn't apply (campaigns are
  always STRICT — there's no "immediate user-utility" justification
  for a marketing blast on an UNDECIDED user). A separate method
  makes that contract explicit: there's no `event` parameter that
  could open the OPERATIONAL backdoor.
- Smaller change surface — no new DomainEventType for downstream
  consumers to handle.

Cons:
- Two consent-check methods to maintain. If the strict-opt-in
  semantics ever change, both must be updated. Mitigated by a small
  shared helper plus a wiring-guard test.

## Decision

**Option B.** Add `MarketingConsentGate.mayReceiveCampaign(userId):
Boolean` as a dedicated method. Strict-opt-in (GRANTED only), no
OPERATIONAL backdoor possible.

The campaign worker calls it once per recipient pre-send (re-check
after `/schedule` snapshot). The wiring-guard test
(`MarketingCategoryWiringTest`) gets an explicit exception for
`"EMAIL_CAMPAIGN_SEND"` in the gate↔mapping equality assertion;
a separate test pins the campaign-special → PROMO_CAMPAIGNS mapping.

## Consequences

### Positive
- `DomainEventType` keeps its outbox-shape semantics.
- `mayReceiveCampaign` can never accidentally relax to OPERATIONAL.
- Wiring-guard tests document the special case explicitly.
- Easier to reason about: campaign code paths never need to look up
  a DomainEventType to find the consent gate; they call the
  method directly.

### Negative
- Two methods on `MarketingConsentGate` (mitigated: shared helper,
  small surface).
- `MarketingCategoryWiringTest` needs the campaign-special exception
  documented (done: `EMAIL_CAMPAIGN_KEYS` set in the test).

### Migration / reversibility
- Cheap to reverse. If we later decide to fold campaigns into
  `DomainEventType`, the method becomes a thin wrapper around
  `shouldSend(userId, EMAIL_CAMPAIGN_SEND)`. No data migration.

## References

- `MarketingConsentGate.kt:146` — `mayReceiveCampaign` impl.
- `MarketingCategoryWiringTest.kt:38` — the explicit campaign-special
  exception in the 1:1 invariant.
- ADR 0010 — feature-flag abstraction (similar "method, not enum"
  reasoning for keeping the central registry small).
