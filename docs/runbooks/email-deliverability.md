# Runbook — Email deliverability

How transactional email actually leaves Qleex servers, what guarantees we
make to recipients, and how to investigate when something goes wrong.

## Architecture (one-paragraph version)

The Spring Boot backend builds an `OutgoingEmail` envelope (subject, HTML,
plain text, 8 compliance headers, tags, configuration set) and hands it to
`YandexPostboxEmailProvider`. The provider serialises a MIME `RawMessage`
and POSTs to the Postbox endpoint via the AWS SES v2 SDK. Postbox accepts
or rejects synchronously. Asynchronously, Postbox emits Bounce / Complaint /
Delivery / Open / Click / Subscription events into a Yandex Data Streams (YDS)
stream backed by a serverless YDB database. A Cloud Function bridge with a
`data_streams` trigger receives each batch (already JSON-decoded), HMAC-signs
each event, and POSTs to `/api/v1/webhooks/postbox`. The receiver verifies
signature + replay
window, deduplicates, and dispatches to the per-event handler.

## Provider configuration

Production settings live in `application.yml` under `app.email.postbox`:

```yaml
app.email.postbox:
  endpoint: https://postbox.cloud.yandex.net
  access-key: ${POSTBOX_ACCESS_KEY}      # from Lockbox bundle qleex-prod-postbox
  secret-key: ${POSTBOX_SECRET_KEY}      # from Lockbox bundle qleex-prod-postbox
  webhook-secret: ${POSTBOX_WEBHOOK_HMAC_SECRET}
  default-from-address: noreply@qleex.com
  default-from-name: Qleex
  configuration-sets:
    tracked: qleex-prod-transactional-tracked      # ANALYTICS=FULL
    untracked: qleex-prod-transactional-untracked  # ANALYTICS=REDUCED|OFF
```

The configuration sets are provisioned by `infra/terraform/modules/postbox`.
Their names must match the Terraform-provisioned values exactly; the backend
fail-fasts at startup via `PostboxStartupValidator` if either is missing.

## Staged-rollout feature flag

`app.email.feature.enabled-categories` — comma-separated list of email
categories that route to Postbox. Anything not on the list routes to
`MockEmailProvider` (logs only, no real send). Default in non-prod profiles:
empty (everything mocked). Production cutover sequence:

1. Day 0: `OTP` only.
2. Day +2..7: add `BOOKING_CONFIRMED`, `BOOKING_CANCELLED`,
   `REMINDER_24H`, `REMINDER_1H` one at a time, 24 h observation each.
3. Day +7..10: remaining categories.
4. Day +14: bump DMARC to `p=quarantine`.
5. Day +28: bump DMARC to `p=reject`.

The `ALL` umbrella value opens every category in one shot; reserved for the
end of the rollout.

## DKIM, SPF, DMARC — what is published

See `docs/dns-records-template.txt`. Highlights:

- **SPF** — `v=spf1 include:_spf.yandex.net include:postbox.cloud.yandex.net -all`.
  Both Yandex 360 (inbound mailbox) and Postbox (outbound transactional)
  authorised; `-all` rejects everything else.
- **DKIM** — Two parallel selectors. `mail._domainkey` covers Yandex 360 / SMTP
  one-offs. `selector{1,2,3}._domainkey` are CNAMEs to Postbox's Easy DKIM
  endpoints — Postbox manages key rotation (annual, automatic). The Terraform
  module surfaces the three CNAME targets via `module.postbox.dkim_records`.
- **DMARC** — Staged: p=none → p=quarantine (pct=25 → 100) → p=reject. Reports
  to `dmarc-reports@qleex.com` (`rua=`) and `dmarc-forensic@qleex.com` (`ruf=`).
- **MTA-STS + TLS-RPT** — Both published. Policy file at
  `https://mta-sts.qleex.com/.well-known/mta-sts.txt`.
- **BIMI** — DNS record reserved at `default._bimi.qleex.com`. VMC certificate
  procurement deferred (~$1500/yr, Russian-payment friction).

Pre-flight before any cutover: `./deploy/scripts/check-email-dns.sh qleex.com`.
Exit 1 means DO NOT cut over.

## Onboarding a new sender domain

1. Add the new domain (or subdomain) to `infra/terraform/modules/postbox` as
   a separate `yandex_postbox_email_identity` block — or instantiate the
   module a second time with `var.sender_domain` set differently.
2. `tofu apply` — Postbox issues 3 DKIM CNAMEs.
3. Publish the CNAMEs via the DNS module.
4. Wait ≤ 5 minutes for verification (Postbox polls automatically).
5. Run `./deploy/scripts/check-email-dns.sh <new-domain>` to confirm.
6. Add the SPF include to the new domain's apex TXT.
7. Add a DMARC TXT at `_dmarc.<new-domain>` mirroring the qleex.com policy.

## DKIM rotation cadence

Postbox auto-rotates Easy DKIM annually. We do nothing — the CNAMEs in DNS
point to Postbox's selectors, and Postbox swaps the underlying public keys on
its side. Verify post-rotation by running the DNS pre-flight: the targets
should still resolve, and a smoke-test send should produce a header
`DKIM-Signature: v=1; a=rsa-sha256; ... d=qleex.com;` that Gmail / Yandex Mail
report as PASS.

If Postbox issues a NEW selector (e.g. `selector4._domainkey` for a key-size
upgrade), the Terraform `module.postbox.dkim_records` output adds the new
entry; re-apply DNS and the new CNAME goes live.

## Suppression list

Postbox is the source of truth. The provider returns `REJECTED_SUPPRESSED`
on `MessageRejected` for suppressed addresses; we record `failureClass=PERMANENT`
on the delivery row. Inspect or reactivate via the admin endpoints:

```
GET  /api/v1/admin/email/postbox/suppressions          # paged list
POST /api/v1/admin/email/postbox/suppressions/{email}/reactivate   # audited
```

Reactivation is audited via `AuditService` with `event=POSTBOX_SUPPRESSION_REACTIVATED`.

No parallel local table in v1 — pre-send latency is acceptable. Revisit if
metrics show suppression-list hit rates above 10 % of sends.

## DMARC report processing

`dmarc-reports@qleex.com` (rua=) is the aggregate-report inbox. We currently
rely on the manual review of weekly summaries — third-party DMARC dashboards
(Postmark DMARC, dmarcian, easyDMARC) are deferred until volume justifies a
subscription. Look for:

- `disposition=none` rows where `dkim=fail` AND `spf=fail` — these are
  unauthorised senders impersonating qleex.com. If volume is non-trivial,
  delay any further p=quarantine→p=reject step until investigated.
- `count` for an SPF/DKIM-aligned source we don't recognise — check Postbox
  versus Yandex 360 IP ranges.

`dmarc-forensic@qleex.com` (ruf=) is the failure-reports inbox; expect
near-zero volume. A spike there means a real campaign is being rejected and
needs immediate inspection.

## Investigating a delivery failure

Symptom: a user complains they didn't receive a transactional email.

1. Look up the `notification_deliveries` row by recipient + outbox event:
   ```sql
   SELECT id, status, failure_class, error_message, provider_message_id, created_at, sent_at, failed_at
   FROM notification_deliveries
   WHERE recipient = 'user@example.com'
     AND channel = 'EMAIL'
   ORDER BY created_at DESC
   LIMIT 5;
   ```
2. Decide on `status`:
   - `PENDING` → outbox processor stalled. Check
     `NotificationDeliveryRetryProcessor` logs.
   - `SENT` but no Delivery webhook arrived → check the Cloud Function bridge
     logs in YC console; the bridge logs every event POST. If the bridge
     looks healthy, look at the recipient MX — could be a downstream block.
   - `FAILED` with `failureClass=PERMANENT` → suppressed or invalid recipient.
     `error_message` carries the SES reason. Reactivate via admin endpoint
     only after confirming with the user.
   - `FAILED` with `failureClass=TRANSIENT` after exhausted retries → ops
     incident. `error_message` carries the last SES error code; cross-check
     against the table in `YandexPostboxEmailProvider`'s class-level KDoc.
3. If the row says `SENT` and a `Delivery` webhook arrived but no `Open`
   webhook ever did, the user either didn't open the email or Postbox tracking
   is disabled (i.e. the recipient's `ConsentService.getEffectiveAnalyticsMode`
   is anything other than FULL — that is BY DESIGN, see invariant 1 of the
   email plan).

## Investigating a webhook outage

Symptom: deliveries flip to SENT but Bounce/Complaint never arrive — or
nothing flips at all.

1. Bridge logs (Cloud Function logs in YC console). Search for `postbox-bridge:
   deliver failed`. The error shape comes from `deploy/postbox-webhook-bridge/index.js`.
   If the function is invoked but no records arrive, inspect the YDS stream's
   "Data introspection" tab in the console — Postbox should be writing batches
   per minute under load. No records = configuration-set event-destination not
   wired (re-run `provision-postbox.sh`) or Postbox identity not VERIFIED.
2. Backend logs: search for `Postbox webhook` — the controller logs every
   reject path with a metric tag (`missing_header`, `malformed_header`,
   `replay_window`, `signature_mismatch`, `misconfigured_secret`).
3. If `signature_mismatch` is firing: the bridge's `QLEEX_WEBHOOK_SECRET` and
   the backend's `app.email.postbox.webhook-secret` have drifted. Re-deploy
   both with the same value from Lockbox secret `qleex-prod-postbox`.
4. If `misconfigured_secret` fires: the backend booted without the
   `POSTBOX_WEBHOOK_HMAC_SECRET` env var. Check Lockbox bundle mount.
5. If `replay_window` fires: the bridge's clock is more than 5 min off vs the
   backend's clock. Worst-case: Cloud Function machines drift; restart the
   function (which forces a re-instantiation on a fresh kernel clock).

## Acceptance gate before merging Postbox-affecting code

- [ ] `./gradlew test` (the 2968-test baseline) green.
- [ ] If the change touches the provider, the WireMock test for the new code
      path passes — see `YandexPostboxEmailProviderTest`.
- [ ] If the change touches the webhook receiver,
      `PostboxWebhookSignatureTest` + `PostboxWebhookControllerTest` still
      green.
- [ ] If the change touches DKIM / SPF / DMARC: `./deploy/scripts/check-email-dns.sh`
      against the sandbox env passes BEFORE prod cutover.
- [ ] If the change adds a new email category: feature-flag default in
      non-prod profiles is empty (everything mocked).
