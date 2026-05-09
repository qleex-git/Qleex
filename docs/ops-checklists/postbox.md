# Ops checklist — Yandex Cloud Postbox

Step-by-step provisioning of Postbox for a Qleex environment (sandbox first,
then prod). Mirrors the structure of `yandex-cloud-bootstrap.md`. Every command
is verified against the current code/Terraform layout — flag drift to whoever
last touched `infra/terraform/modules/postbox/` or
`deploy/scripts/provision-postbox.sh`.

> **Why this isn't pure Terraform.** The yandex-cloud/yandex provider (~> 0.135)
> does NOT expose `yandex_postbox_*` resources. Postbox is SES v2-compatible;
> identity + configuration sets + event-destination subscriptions are
> provisioned via `aws sesv2` calls against the Postbox endpoint. The
> `provision-postbox.sh` script handles those steps; Terraform handles the
> IAM + YDB serverless DB + YDS stream + Cloud Function bridge.

## Prerequisites

- `yc` CLI installed and authenticated against the target Yandex Cloud
  organisation.
- `tofu` (or `terraform`) ≥ 1.10 on PATH.
- `aws` CLI ≥ 2.x on PATH; configured with profile `qleex-postbox` pointing
  at static keys for an SA with `postbox.editor` role at the target folder.
  (Terraform can't issue this profile because it must reference Postbox-issued
  static keys minted from a separate `postbox.editor`-scoped SA. Create that
  SA + key out of band; `~/.aws/credentials` keeps the profile.)
- `jq` on PATH.
- The target folder already has the standard Qleex stack applied (VPC, Lockbox
  bundle for app-env, DNS zone). The Postbox module composes on top of that.
- Working knowledge of Lockbox + the Qleex `gen-secrets.sh` flow (see
  `OPS_SECRETS.md`).

## 1. Generate the webhook signing secret

```bash
./deploy/scripts/gen-secrets.sh --only postbox
```

Output: a 64-char hex secret labelled `POSTBOX_WEBHOOK_HMAC_SECRET`. The
script writes it to a local `.secrets/<env>/postbox.tfvars` (gitignored).
Never echo this value anywhere else; the Terraform module marks the variable
`sensitive`, but the input file is the easiest leak path.

## 2. Apply the Terraform module

```bash
cd infra/terraform/environments/<env>
tofu init                                             # if first time
tofu plan -var-file=../../../.secrets/<env>/postbox.tfvars
tofu apply -var-file=../../../.secrets/<env>/postbox.tfvars
```

This provisions:

- `yandex_ydb_database_serverless` — backs the event stream.
- `yandex_ydb_topic` — the YDS stream Postbox writes events to.
- `yandex_iam_service_account` × 2 — `qleex-<env>-postbox-sender` (backend) and
  `qleex-<env>-postbox-bridge` (Cloud Function).
- `yandex_iam_service_account_static_access_key` for the backend.
- `yandex_function` + `yandex_function_trigger` (data_streams) — the bridge.

Lockbox bundle `qleex-<env>-postbox` carries the access keys + webhook secret.
The backend mounts these as POSTBOX_* env vars at boot.

## 3. Provision the Postbox-side resources via aws-cli

```bash
./deploy/scripts/provision-postbox.sh <env> <sender-domain>
# Example:
# ./deploy/scripts/provision-postbox.sh sandbox sandbox.qleex.com
```

The script reads Terraform outputs (`yds_stream`, `configuration_sets`,
`bridge_service_account_id`) and runs:

1. `aws sesv2 create-email-identity` — registers the sender domain. Postbox
   issues 3 DKIM CNAMEs; the script writes the response JSON to
   `.secrets/<env>/postbox-identity.json` for the operator to publish in DNS.
2. `aws sesv2 create-configuration-set` × 2 — creates
   `qleex-<env>-transactional-tracked` and `qleex-<env>-transactional-untracked`.
3. `aws sesv2 put-configuration-set-tracking-options` on the TRACKED set —
   wires the click-tracking redirect domain.
4. `aws sesv2 create-configuration-set-event-destination` × 2 — wires both
   sets to the YDS stream via Kinesis Firehose destination.

Idempotent: re-running skips `AlreadyExists` errors with a "(already exists,
skipped)" line. Safe to re-run after a partial failure.

## 4. Publish the DKIM CNAMEs

The CNAME targets are in `.secrets/<env>/postbox-identity.json` under
`DkimAttributes.Tokens`. Each token forms a CNAME of the shape:

```
<token>._domainkey.<sender-domain>.   IN   CNAME   <token>.dkim.amazonses.com.
```

Apply via the DNS module's `cname_records` map or directly in the registrar
panel. TTL 300.

## 5. Verify DNS

```bash
./deploy/scripts/check-email-dns.sh <sender-domain>
```

Expected: zero errors. SPF must include `postbox.cloud.yandex.net` (apex TXT,
manually edited or via DNS module). DKIM CNAMEs must resolve. DMARC at
`p=none` minimum (early stage), `p=quarantine` / `p=reject` later.

If the script exits 1 — STOP. DO NOT proceed to send. Fix DNS first.

## 6. Verify the Postbox identity

```bash
aws sesv2 get-email-identity \
  --endpoint-url=https://postbox.cloud.yandex.net \
  --profile qleex-postbox \
  --email-identity <sender-domain>
```

Expected: `VerifiedForSendingStatus: true`, `DkimAttributes.Status: SUCCESS`.
If still PENDING after 10 min, DNS records likely haven't propagated — re-run
the DNS check, give it more time.

## 7. Smoke-test send (sandbox only)

Boot the backend with the sandbox identity and send to a personal mailbox:

```bash
POSTBOX_ACCESS_KEY=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_ACCESS_KEY) \
POSTBOX_SECRET_KEY=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_SECRET_KEY) \
POSTBOX_WEBHOOK_HMAC_SECRET=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_WEBHOOK_HMAC_SECRET) \
EMAIL_FEATURE_ENABLED_CATEGORIES=OTP \
./gradlew bootRun --args='--spring.profiles.active=local,prod-like-local'
```

Trigger the OTP flow from the qleex-web sandbox. Verify in:

- **Gmail** — `DKIM-Signature: ... d=qleex.com;` + `Authentication-Results: ...
  dmarc=pass`.
- **Yandex Mail** — same checks; the inbox-level "Unsubscribe" button appears.
- **Mail.ru** — message lands in inbox, not spam.
- **Outlook 365** — DKIM + DMARC pass.
- **Apple Mail** — renders correctly in dark mode.
- **ProtonMail** — DKIM passes, plain-text alternative intact.

Six-client cross-check is the acceptance gate. If any client flags the
message or routes to spam, DO NOT proceed to prod.

## 8. Webhook plumbing smoke-test (sandbox)

1. Send to a known-bouncing recipient. Within 10 s the
   `notification_deliveries` row should flip to FAILED with
   `failure_class=PERMANENT`. Confirm the bridge logs show a successful POST
   (`yc serverless function logs <function-id>`) and the backend logs show
   `Postbox webhook applied: deliveryId=...`.
2. Mark a delivered message as Spam in your inbox. Within Postbox's complaint
   window, an audit log row appears with `event=POSTBOX_COMPLAINT` and the
   user is added to `notification_category_opt_outs`.
3. Open a delivered message (with ANALYTICS=FULL on the recipient's user row).
   `notification_email_engagement` row appears with `action=OPEN`.
4. Click a link in a delivered message — `action=CLICK` row appears.
5. Hit the unsubscribe URL via the inbox-level button — applies an opt-out
   audited as `source=mailbox-one-click`.

If any of (1)–(5) doesn't happen, walk:
- **YDS stream** — open the stream in YC console, "Data introspection" tab.
  Should show batches per minute under load. No batches = configuration-set
  event destination not wired (re-run `provision-postbox.sh`).
- **Bridge logs** — `yc serverless function logs <function-id>`. Should show
  `processed: N` lines.
- **Backend logs** — `grep "Postbox webhook"`. Reject reasons go through the
  metric tag system (see `email-deliverability.md`).

## 9. Prod cutover

- [ ] Steps 1–8 GREEN in sandbox for at least 48 h.
- [ ] DMARC `p=none` published on prod with reports flowing for ≥ 14 days.
- [ ] Apply Terraform module to prod folder + run `provision-postbox.sh prod
      qleex.com` (steps 1–7 again, this time against `environments/prod`).
- [ ] Flip prod feature flag to `OTP` only.
- [ ] Monitor for 48 h. Bounce rate < 0.5 %, complaint rate < 0.1 %.
- [ ] Add categories per the email-deliverability runbook's staged rollout.

## 10. Rollback

If the dashboard alerts (bounce rate / complaint rate / send rate drop) fire:

1. Set `app.email.feature.enabled-categories` to a list excluding the
   problematic category. Backend rereads the env var per send, so this takes
   effect on the next send (no restart needed).
2. Failed deliveries from the affected category land in
   `notification_deliveries` with `status=FAILED`; the existing
   `NotificationDeliveryRetryProcessor` keeps replaying transient ones, so
   queued events don't drop on the floor.
3. Investigate. Common root causes: SPF / DKIM regression on a newly-issued
   key, Postbox sending limit hit, recipient-domain blocklist (search
   `error_message` for "blocked" or "spam").

## 11. Annual rotation

**Backend static access keys.**

```bash
cd infra/terraform/environments/<env>
tofu apply -replace=module.postbox.yandex_iam_service_account_static_access_key.backend_postbox \
  -var-file=../../../.secrets/<env>/postbox.tfvars
```

The `qleex-<env>-postbox` Lockbox bundle picks up the new keys on apply (the
module re-emits them as outputs into `module.postbox_secrets.entries`). The
backend rereads on next deploy / pod restart.

**Webhook signing secret.** Re-run `gen-secrets.sh --only postbox`, re-apply
Terraform, re-deploy the backend. Window the rotation in low-traffic hours;
a 30-second send pause covers the bridge picking up the new env var.

**DKIM keys.** Postbox auto-rotates Easy DKIM annually. We do nothing — the
CNAMEs in DNS point to Postbox's selectors, and Postbox swaps the underlying
public keys on its side. Verify post-rotation by re-running
`./deploy/scripts/check-email-dns.sh <sender-domain>`.
