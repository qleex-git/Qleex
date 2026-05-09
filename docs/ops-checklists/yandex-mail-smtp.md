# Yandex Mail for Domain — `noreply@qleex.com`

> **STATUS — 2026-05-09 — DEPRECATED FOR OUTBOUND.**
> Outbound transactional email moved to Yandex Cloud Postbox (see
> [`postbox.md`](./postbox.md) and the `email-deliverability` runbook).
> This checklist remains the source of truth for the **inbound** mailbox
> setup — `support@qleex.com`, `dmarc-reports@qleex.com`, `tls-reports@qleex.com`,
> `bounces@qleex.com`. Skip the SMTP-send sections; Postbox sends on the
> qleex.com identity, Yandex 360 only receives.

**I-block**: I27-5 (inbound only — outbound superseded by I-postbox)
**Effort**: ~1 hour (incl. DNS propagation wait)
**Pre-requisites**: `qleex.com` domain owned, DNS access at registrar / Yandex Cloud DNS, completed [`dns-records-template.txt`](../dns-records-template.txt) review
**Cost**: free tier (Yandex 360 Light) up to 5 mailboxes; Mail Pro ~190 ₽/mailbox/month for ≥5

## Pre-flight

- [ ] Decide tier — Light is fine for prod (just `noreply@`, `dpa@`,
      `privacy@`, `dmarc@`, `support@` mailboxes — 5 max). Pro adds
      compliance features but starts billing per-seat.
- [ ] Apex domain MX must be unset OR point at our chosen mail
      provider — Yandex 360 won't activate while another provider
      claims MX for the domain.
- [ ] DNS provider chosen: Yandex Cloud DNS (default for our infra)
      OR registrar (reg.ru / RU-CENTER). Both work; Yandex Cloud DNS
      is preferred so Terraform manages records.

## Walkthrough

### Step 1 — register the domain in Yandex 360

1. Open https://360.yandex.ru/admin → "Подключить домен".
2. Enter `qleex.com` → "Подключить".
3. Yandex shows verification options:
   - **DNS-TXT**: add a TXT record like `_yamail-verification=...`
     to the apex `qleex.com.`. Easiest.
   - HTML file: upload to `/.well-known/yamail-verification.html`.
   - Email link: send to existing admin@qleex.com (impossible if
     you're setting up from scratch).
4. Choose DNS-TXT, copy the record value, add via Terraform:
   ```hcl
   txt_records = {
     ...
     "@" = { ttl = 3600, values = ["yamail-verification=<value>"] }
   }
   ```
5. `tofu apply` → wait 5-10 min for DNS propagation → click "Verify"
   in Yandex 360 admin.

### Step 2 — wire MX records

After domain ownership is verified, Yandex 360 prompts to set MX:

1. Single MX record: `10 mx.yandex.net.` on apex `qleex.com.`.
2. Add via Terraform:
   ```hcl
   mx_records = {
     "@" = { ttl = 3600, values = ["10 mx.yandex.net."] }
   }
   ```
3. `tofu apply` → propagation 5-10 min.

### Step 3 — enable DKIM

1. In Yandex 360 admin → Domains → `qleex.com` → DKIM tab.
2. Click "Включить DKIM" → 2048-bit key generated.
3. **Copy the public-key body** (long base64 string starting with
   `v=DKIM1; k=rsa; p=...`).
4. Add to Terraform `txt_records` under selector `mail._domainkey`:
   ```hcl
   "mail._domainkey" = {
     ttl = 3600,
     values = ["v=DKIM1; k=rsa; p=<long-base64-from-yandex>"]
   }
   ```
5. `tofu apply` → wait 5 min → click "Verify" in Yandex DKIM tab.

### Step 4 — create the mailboxes

1. Yandex 360 admin → Users → "Add user".
2. Create `noreply@qleex.com`:
   - Имя: `Qleex`, Фамилия: `Notifications`
   - Display name: `Qleex` (this shows in subject lines)
   - Password: strong, 16+ chars (saved in 1Password)
3. Repeat for `dmarc@qleex.com`, `privacy@qleex.com`, `dpa@qleex.com`,
   `support@qleex.com`.

### Step 5 — generate app password for SMTP

DO NOT use the human password from Step 4 for SMTP. Yandex requires
a dedicated app password.

1. Log into `noreply@qleex.com` once via web (https://mail.yandex.ru).
   This forces account activation and 2FA setup.
2. Visit https://id.yandex.ru/security → "Application passwords".
3. Click "Add password" → choose "Mail (SMTP)" → 16-char token
   appears once. Copy immediately.
4. Save under `SMTP_PASSWORD` in `1Password`. NEVER store the human
   password here.

### Step 6 — apply the rest of the email DNS records

Now that DKIM works, finalise SPF + DMARC + MTA-STS + TLS-RPT per
[`dns-records-template.txt`](../dns-records-template.txt):

```hcl
txt_records = {
  ...
  "@" = { ttl = 3600, values = ["v=spf1 include:_spf.yandex.net -all"] }
  "_dmarc" = { ttl = 3600, values = ["v=DMARC1; p=none; rua=mailto:dmarc@qleex.com; ruf=mailto:dmarc@qleex.com; pct=100; adkim=s; aspf=s"] }
  "_mta-sts" = { ttl = 3600, values = ["v=STSv1; id=2026050501"] }
  "_smtp._tls" = { ttl = 3600, values = ["v=TLSRPTv1; rua=mailto:tls-rpt@qleex.com"] }
}
```

`mta-sts.txt` policy file is already deployed at
`https://mta-sts.qleex.com/.well-known/mta-sts.txt` (per Batch 2).

`tofu apply` → propagation 5-10 min.

### Step 7 — configure reverse DNS for the prod VM

VM-side outbound mail isn't sent from Yandex's relay (we use
SMTP-relay through Yandex 360), so reverse DNS for the VM is for
non-mail purposes. Skip this step unless you switch to direct VM
sending (don't — Yandex's relay handles deliverability for you).

## Map results to env vars

| Yandex 360 cabinet field | `.env.prod` / Lockbox key |
|---|---|
| Mailbox `noreply@qleex.com` | `SMTP_USERNAME=noreply@qleex.com` + `SMTP_FROM_ADDRESS=noreply@qleex.com` |
| Display name | `SMTP_FROM_NAME=Qleex` |
| App password (Step 5) | `SMTP_PASSWORD` |
| Yandex relay host | `SMTP_HOST=smtp.yandex.ru` (fixed) |
| TLS/SSL port | `SMTP_PORT=465` (SMTPS) |

## Verification

### Mail-tester (one-shot, ~5 min)

1. Visit https://www.mail-tester.com — get the unique throwaway
   address shown (e.g. `test-abc123@srv1.mail-tester.com`).
2. Trigger a real email from Qleex backend to that address (any
   booking confirmation / OTP via the admin endpoint that exists
   at `/api/v1/admin/notifications/test` — TODO if you haven't
   added one, just create a manual SMTP send via `swaks` from the
   VM):
   ```bash
   swaks --to test-abc123@srv1.mail-tester.com \
         --from noreply@qleex.com \
         --server smtp.yandex.ru:465 --tls --auth-user noreply@qleex.com \
         --auth-password "$SMTP_PASSWORD" \
         --header "Subject: Mail-tester probe" \
         --body "Hello from Qleex"
   ```
3. Refresh mail-tester.com page → score appears in 30-60s.
4. **Target**: 9/10 or 10/10. SPF=pass, DKIM=pass, DMARC=pass.

### Inbox tests (manual, ~10 min total)

Send the same email to test addresses on each provider; verify
**Inbox**, not Spam:

- Gmail
- Yandex
- Mail.ru / inbox.ru
- Outlook.com
- ProtonMail (extra strict)

Open headers, look for `Authentication-Results: ...spf=pass;
dkim=pass; dmarc=pass`.

## Common pitfalls

- **DKIM record formatting**: Yandex returns the public key as a
  multi-line string with literal newlines. When pasting into
  Terraform `txt_records`, strip newlines + spaces — TXT records
  must be a single quoted string (or chunked in 255-char pieces,
  which the Yandex resource handles transparently).
- **SPF too permissive**: don't add `include:_spf.google.com` etc.
  unless you actually use Google as a sub-sender. Each `include:`
  expands the SPF "10 lookup" budget — exceeding it sets SPF=permerror.
- **Trying to send before DKIM propagates**: Yandex marks the
  DKIM tab as "Verified" but downstream resolvers need 5-30 min
  more. Don't promote DMARC to `quarantine` until you see
  Authentication-Results dkim=pass at all 5 providers.
- **App password expires** if not used for 365 days — Yandex
  rotates silently. Ours sends OTP daily so this won't bite, but
  document it.
- **MTA-STS policy `id` not bumped** — when you change `mta-sts.txt`
  body (mode, mx, max_age), you MUST bump the `id=` in the
  `_mta-sts` TXT record. Otherwise resolvers cache the old policy
  for `max_age` (1 week with our config).

## Rotation

`SMTP_PASSWORD` rotates per `docs/secrets-rotation.md` "SMTP_PASSWORD":
- Yandex ID → application passwords → new + old kept active
- Update Lockbox → fetch + restart backend
- Wait 24h confirming sends work → revoke old password.

## See also

- [`docs/email-deliverability-checklist.md`](../email-deliverability-checklist.md) — full deliverability runbook
- [`docs/dns-records-template.txt`](../dns-records-template.txt) — final DNS state
- [`docs/secrets-rotation.md`](../secrets-rotation.md) "SMTP_PASSWORD"
- Yandex 360 admin: https://360.yandex.ru/admin
