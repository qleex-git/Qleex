# Email deliverability checklist (I37)

Goal: OTP / booking-confirmation emails reach Inbox (not Spam) on Gmail / Yandex / Mail.ru / corporate Exchange. Failure here breaks auth flow.

## Pre-deploy DNS (one-time)

Apply records from [`dns-records-template.txt`](dns-records-template.txt):

- [ ] **MX** → `10 mx.yandex.net.`
- [ ] **SPF** TXT on apex: `v=spf1 include:_spf.yandex.net -all`
- [ ] **DKIM** TXT on `mail._domainkey.qleex.com` — copy from Yandex 360 console
- [ ] **DMARC** TXT on `_dmarc.qleex.com` — start at `p=none` (monitor mode)
- [ ] **MTA-STS** TXT on `_mta-sts.qleex.com` + serve `mta-sts.txt` policy file at `https://mta-sts.qleex.com/.well-known/mta-sts.txt` (already in `static/.well-known/`)
- [ ] **TLS-RPT** TXT on `_smtp._tls.qleex.com` (recommended, cheap)
- [ ] **Reverse DNS (PTR)** for VM IP → `qleex.com` (set via `yc compute instance update --metadata "ptr=qleex.com"`)

## Yandex 360 setup (one-time)

1. **Connect domain**: https://360.yandex.ru → Domains → Add `qleex.com`. Verify ownership via TXT.
2. **Generate DKIM key**: Domains → `qleex.com` → DKIM → "Generate". Copy public key body into the DNS TXT record.
3. **Wait for DKIM propagation** (5-30 min) → click "Verify" in console.
4. **Create mailbox**: `noreply@qleex.com` with strong password.
5. **Generate app password** (NOT account password — required for SMTP):
   - https://id.yandex.ru/security → Application passwords → Mail → SMTP → copy 16-char token
   - This is the value for `SMTP_PASSWORD` env var (see `docs/env.prod.example`)

## Verification (post-deploy, before launch)

### 1. Mail-tester.com
Send a test email from `noreply@qleex.com` to the unique address shown on https://www.mail-tester.com (one-shot, free):

- [ ] Score ≥ 9/10
- [ ] SPF: pass
- [ ] DKIM: pass
- [ ] DMARC: pass
- [ ] No spam-trigger words flagged in body
- [ ] Reverse DNS resolves correctly

### 2. Multi-provider Inbox tests
Send the same OTP-style email to test addresses on each major provider; verify it lands in **Inbox**, not **Spam**:

- [ ] gmail.com
- [ ] yandex.ru / yandex.com
- [ ] mail.ru / inbox.ru / list.ru / bk.ru
- [ ] outlook.com / hotmail.com (corporate Exchange behaves similarly)
- [ ] proton.me (privacy-focused — extra strict)

For each — open headers, confirm:
- `Authentication-Results:` shows `spf=pass dkim=pass dmarc=pass`
- `Received-SPF:` line includes our IP / Yandex relay

### 3. Postmaster Tools (long-term monitoring)
Register sending domain with each major provider's postmaster console:

- [ ] **Google Postmaster Tools**: https://postmaster.google.com → add `qleex.com`, verify TXT record. Watch spam rate, IP/domain reputation, encryption.
- [ ] **Yandex Postmaster**: https://postmaster.yandex.com — same flow.
- [ ] **Mail.ru Postoffice**: https://postoffice.mail.ru — same.

Set up weekly review during launch month; monthly after stable.

### 4. DMARC report ingestion
DMARC reports come as XML attachments to `dmarc@qleex.com`. Options:

- **Cheap**: alias to ops Telegram or weekly digest email. Eyeball.
- **Better**: ingest into a parser (free tier: https://dmarcian.com, https://easydmarc.com — both have free up to 5k volumes).
- **Self-hosted**: `parsedmarc` python tool → push to Loki / Grafana.

Watch for:
- Sources sending as `qleex.com` that aren't us (= compromise / shadow IT)
- Forwarder failures (DKIM survives forwarding, SPF doesn't — expected)
- Sustained `failed` count at non-zero baseline

### 5. Promote DMARC policy
Timeline (from ZERO emails sent):
- Week 0: deploy with `p=none`. Send first emails.
- Week 2: review reports. If clean, change to `p=quarantine; pct=10`.
- Week 3: `p=quarantine; pct=50` if no legitimate sources flagged.
- Week 4: `p=quarantine; pct=100`.
- Week 6+: `p=reject` (only after 4 weeks zero illegitimate-source incidents).

Document the timeline in `docs/postmortems/` if you ever have to roll back.

## Operational triggers

- **Inbox→Spam regression detected**: file SEV3, capture mail-tester score, capture Postmaster Tools reputation, check DMARC reports for new failed source.
- **OTP flow break (users not getting codes)**:
  1. Check `email_sent_total` / `email_failed_total` Prom metrics
  2. Check Yandex SMTP relay status (https://status.yandex.ru)
  3. Send manual test to your own address — does it land?
  4. If wide failure → file SEV2, fall back to SMS OTP only (`SmsSender` still works) until restored.

## References

- RFC 7208 (SPF), RFC 6376 (DKIM), RFC 7489 (DMARC), RFC 8461 (MTA-STS), RFC 8460 (TLS-RPT), RFC 9092 (BIMI)
- M3AAWG Sender Best Practices: https://www.m3aawg.org/sites/default/files/m3aawg_senders_bcp_ver3-2015-02.pdf
- Internal: `docs/dns-records-template.txt`, `docs/env.prod.example`
