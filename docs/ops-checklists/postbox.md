# Ops checklist — Yandex Cloud Postbox

Step-by-step provisioning of Postbox for a Qleex environment (sandbox first,
then prod). Mirrors the structure of `yandex-cloud-bootstrap.md`. Every command
is verified against the current code/Terraform layout — flag drift to whoever
last touched `infra/terraform/modules/postbox/`.

## Prerequisites

- `yc` CLI installed and authenticated against the target Yandex Cloud
  organisation.
- `tofu` (or `terraform`) ≥ 1.10 on PATH.
- The folder where Postbox runs already exists and has the standard Qleex
  resources applied (VPC, Lockbox bundles for app-env, DNS zone). Postbox
  module composes on top of that.
- Working knowledge of Lockbox + the Qleex `gen-secrets.sh` flow (see
  `OPS_SECRETS.md`).

## 1. Generate the webhook signing secret

```bash
./deploy/scripts/gen-secrets.sh --only postbox
```

Output: a 64-char hex secret labelled `POSTBOX_WEBHOOK_HMAC_SECRET`. The
script writes it to a local `.secrets/<env>/postbox.tfvars` (gitignored). DO
NOT echo or log this value anywhere else; the Terraform module marks the
variable `sensitive`, but the input file is the easiest leak path.

## 2. Apply the Postbox module

```bash
cd infra/terraform/environments/<env>
tofu init                                                  # if first time
tofu plan -var-file=../../../.secrets/<env>/postbox.tfvars -target=module.postbox
tofu apply -var-file=../../../.secrets/<env>/postbox.tfvars -target=module.postbox
```

This provisions:

- `yandex_postbox_email_identity` — verified-pending until DNS is published.
- Two `yandex_postbox_configuration_set` — `transactional-tracked` and
  `transactional-untracked`.
- IAM service accounts + access keys for the backend (`postbox.sender`) and
  for the bridge (`logging.reader` + `logging.writer`).
- `yandex_logging_group` — Postbox event relay.
- `yandex_function` + `yandex_function_trigger` — the bridge that
  HMAC-signs events and POSTs to the backend webhook.

After apply, Lockbox bundle `qleex-<env>-postbox` carries the access keys
+ webhook secret. The backend mounts these as POSTBOX_* env vars at boot.

## 3. Publish the DKIM CNAMEs

`tofu output -json` returns `postbox_dkim_cnames_to_publish`. Three records
under `selector{1,2,3}._domainkey.<your-sender-domain>` pointing to
`*.dkim.amazonses.com.`-style targets.

If the DNS module is wired into the same Terraform plan, the records appear
automatically (the module's `cname_records` map merges in
`local.postbox_dkim_cnames`). Otherwise, copy the values into
`docs/dns-records-template.txt` and apply via the DNS provider.

## 4. Verify DNS

```bash
./deploy/scripts/check-email-dns.sh <sender-domain>
```

Expected: zero errors. SPF must include `postbox.cloud.yandex.net` (Terraform
plan adds this automatically; verify the apex TXT contains it). DKIM CNAMEs
must resolve. DMARC at `p=none` minimum (early stage), `p=quarantine` /
`p=reject` later.

If the script exits 1 — STOP. DO NOT proceed to send. Fix DNS first.

## 5. Verify the Postbox identity in YC console

```bash
yc postbox email-identity get --id $(tofu output -raw postbox_identity_id) --folder-id <folder-id>
```

Expected: `verification_status: SUCCESS`. `dkim_verified: true`. If still
PENDING after 10 min, DNS records likely haven't propagated — re-run the
DNS check, give it more time.

## 6. Smoke-test send (sandbox only)

Boot the backend with the sandbox identity and send to a personal mailbox:

```bash
POSTBOX_ACCESS_KEY=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_ACCESS_KEY) \
POSTBOX_SECRET_KEY=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_SECRET_KEY) \
POSTBOX_WEBHOOK_HMAC_SECRET=$(yc lockbox payload get --name qleex-sandbox-postbox --key POSTBOX_WEBHOOK_HMAC_SECRET) \
EMAIL_FEATURE_ENABLED_CATEGORIES=OTP \
./gradlew bootRun --args='--spring.profiles.active=local,prod-like-local'
```

Trigger the OTP flow from the qleex-web sandbox. Verify in:

- **Gmail** — header `DKIM-Signature: ... d=qleex.com;` reports PASS,
  `Authentication-Results: ... dmarc=pass`.
- **Yandex Mail** — same checks; the inbox-level "Unsubscribe" button appears.
- **Mail.ru** — message lands in inbox, not spam.
- **Outlook 365** — DKIM + DMARC pass.
- **Apple Mail** — renders correctly in dark mode.
- **ProtonMail** — DKIM passes, plain-text alternative intact.

Six-client cross-check is the acceptance gate. If any client flags the
message or routes to spam, DO NOT proceed to prod.

## 7. Webhook plumbing smoke-test (sandbox)

1. Send a message to a known-bouncing address (use AWS SES sandbox-style
   `bounce@simulator.amazonses.com` if Postbox supports it, or to a real
   address you can simulate — check Postbox docs). Within 10 s the
   `notification_deliveries` row should flip to FAILED with
   `failure_class=PERMANENT`.
2. Mark a delivered message as Spam in your inbox. Within Postbox's complaint
   processing window (up to 24 h, usually minutes), an audit log row appears
   with `event=POSTBOX_COMPLAINT` and the user is added to the
   `NotificationCategoryOptOut` table.
3. Open a delivered message in your inbox (with ANALYTICS=FULL set on the
   recipient's user row in the test DB). A row appears in
   `notification_email_engagement` with `action=OPEN`.
4. Click a link in a delivered message — `action=CLICK` row appears.
5. Hit the unsubscribe URL via the inbox-level button — applies an opt-out
   audited as `source=mailbox-one-click`.

If any of (1)–(5) doesn't happen, walk the bridge logs (`yc serverless function
logs <function-id>`) and the backend logs (`grep "Postbox webhook"` in the
container output).

## 8. Prod cutover

- [ ] Steps 1–7 GREEN in sandbox for at least 48 h.
- [ ] DMARC `p=none` published on prod with reports flowing for ≥ 14 days.
- [ ] Apply Postbox module to prod folder (steps 1–5 again, this time against
      `environments/prod`).
- [ ] Sandbox-tested, but flip prod feature flag to `OTP` only.
- [ ] Monitor for 48 h. Bounce rate < 0.5 %, complaint rate < 0.1 %.
- [ ] Add categories per the email-deliverability runbook's staged rollout.

## 9. Rollback

If the dashboard alerts (bounce rate / complaint rate / send rate drop) fire:

1. Set `app.email.feature.enabled-categories` to a list excluding the
   problematic category. Backend rereads the env var per send, so this takes
   effect on the next send (no restart needed).
2. Failed deliveries from the affected category land in
   `notification_deliveries` with status=FAILED; the existing
   `NotificationDeliveryRetryProcessor` keeps replaying transient ones, so
   queued events don't drop on the floor.
3. Investigate. Common root causes: SPF / DKIM regression on a newly-issued
   key, Postbox sending limit hit (rare; alert to ops), recipient-domain
   blocklist (search `error_message` for "blocked" or "spam").

## 10. Annual rotation

`yandex_iam_service_account_static_access_key.backend_postbox` rotation:

```bash
cd infra/terraform/environments/<env>
tofu apply -replace=module.postbox.yandex_iam_service_account_static_access_key.backend_postbox \
  -var-file=../../../.secrets/<env>/postbox.tfvars
```

The `qleex-<env>-postbox` Lockbox bundle picks up the new keys on apply (the
module re-emits them as outputs into `module.postbox_secrets.entries`). The
backend rereads on next deploy / pod restart.

The `webhook_signing_secret` rotation: re-run `gen-secrets.sh --only postbox`,
re-apply Terraform, re-deploy the backend. Window the rotation in low-traffic
hours; a 30-second send pause covers the bridge picking up the new env var.
