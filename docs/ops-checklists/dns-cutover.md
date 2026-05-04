# DNS cutover

**I-block**: SD-12 + I26-5 (qleex.ru → qleex.com 301 redirect)
**Effort**: 1-2 hours of operator time + propagation wait (5-30 min)
**Pre-requisites**: VM has stable static IP, certificates issued (or pending Let's Encrypt http-01 challenge), nginx config deployed
**Cost**: free (DNS-side)

This is the last "switch" before launch — flipping `qleex.com`
from "registrar parking" to "live production". Get this wrong and
either users see "site not found" OR Google indexes a half-broken
preview.

## Pre-flight

- [ ] Prod VM up, nginx config in place (snippets included),
      `nginx -t` clean.
- [ ] Backend + frontend containers running (`docker compose -f
      docker-compose.prod.yml ps` shows healthy).
- [ ] Static IP **reserved** (not ephemeral) — if YC reclaims the
      IP during the cutover, recovery takes hours.
- [ ] Ownership of both `qleex.com` AND `qleex.ru` confirmed at
      the registrar.
- [ ] Email DNS records (SPF/DKIM/DMARC/MTA-STS) reviewed in
      [`dns-records-template.txt`](../dns-records-template.txt).
- [ ] No previous high-TTL records still in flight (lower TTL to
      300s 24h BEFORE cutover so changes propagate quickly).

## Walkthrough

### Step 1 — pre-cutover TTL prep (T-24h)

If `qleex.com` already has DNS records at the old provider, lower
their TTL to 300s a full 24 hours before cutover. This shrinks the
window during which users see stale records.

If qleex.com is currently parked (no real records), skip — fresh
records publish at whatever TTL we set.

### Step 2 — choose DNS host

Two options:

**Option A — Yandex Cloud DNS** (preferred):
- Pros: managed by Terraform alongside the rest of infra; one less
  vendor; integrated with Yandex Cloud monitoring.
- Cons: no DNSSEC support yet (vendor-blocked, see
  `infra/terraform/modules/dns/README.md`).

**Option B — registrar-side DNS** (reg.ru / RU-CENTER):
- Pros: registrar offers DNSSEC.
- Cons: separate from infra-as-code; rotating records means manual
  registrar UI clicks, which loses audit trail.

Default: **Option A**. Switch only if compliance team mandates DNSSEC.

### Step 3 — apply DNS records via Terraform (Option A)

`infra/terraform/environments/prod/dns.tf` already imports the dns
module per `dns-records-template.txt`. Adjust placeholders:

```hcl
module "dns" {
  source     = "../../modules/dns"
  zone_name  = "qleex.com"
  folder_id  = var.folder_id
  create_zone = true

  a_records = {
    "@"      = { ttl = 300, values = [module.vm.external_ip] }
    "www"    = { ttl = 300, values = [module.vm.external_ip] }
    "api"    = { ttl = 300, values = [module.vm.external_ip] }
    "master" = { ttl = 300, values = [module.vm.external_ip] }
    "admin"  = { ttl = 300, values = [module.vm.external_ip] }
    "support"= { ttl = 300, values = [module.vm.external_ip] }
    "mta-sts"= { ttl = 300, values = [module.vm.external_ip] }
  }

  cname_records = {
    "status" = { ttl = 300, values = ["qleex-git.github.io."] }
    "cdn"    = { ttl = 300, values = ["cdn.yandexcloud.net."] }
  }

  txt_records = {
    "@"               = { ttl = 3600, values = ["v=spf1 include:_spf.yandex.net -all"] }
    "_dmarc"          = { ttl = 3600, values = ["v=DMARC1; p=none; rua=mailto:dmarc@qleex.com; pct=100; adkim=s; aspf=s"] }
    "mail._domainkey" = { ttl = 3600, values = ["v=DKIM1; k=rsa; p=<from-yandex-360>"] }
    "_mta-sts"        = { ttl = 3600, values = ["v=STSv1; id=2026050501"] }
    "_smtp._tls"      = { ttl = 3600, values = ["v=TLSRPTv1; rua=mailto:tls-rpt@qleex.com"] }
  }

  mx_records = {
    "@" = { ttl = 3600, values = ["10 mx.yandex.net."] }
  }
}
```

```bash
cd infra/terraform/environments/prod
tofu plan
tofu apply
```

### Step 4 — point registrar at Yandex Cloud DNS

After Yandex creates the zone, Terraform output gives 4 NS records:

```
ns1.yandexcloud.net
ns2.yandexcloud.net
```

(Yandex uses a 2-server cluster, not 4 like AWS — that's fine.)

At the registrar (reg.ru / RU-CENTER):
1. Log in → domain `qleex.com` → DNS settings.
2. Switch from "Use registrar's DNS" to "Custom NS".
3. Enter `ns1.yandexcloud.net` + `ns2.yandexcloud.net`.
4. Save. Propagation: 24-48h for top-level NS change globally,
   though most resolvers see it within an hour.

### Step 5 — qleex.ru → qleex.com 301 redirect

`qleex.ru` is owned but not used directly — set a permanent redirect
so any external links point at the canonical domain.

Two ways:

**Method 1**: at the registrar's "domain forwarding" feature (if
they offer it). Set `qleex.ru` → 301 → `https://qleex.com`. Most
RU registrars have this.

**Method 2**: minimal nginx server block (if registrar doesn't):

Add to `qleex.conf.hardened`:

```nginx
server {
  listen 443 ssl;
  http2 on;
  server_name qleex.ru www.qleex.ru;
  ssl_certificate     /etc/letsencrypt/live/qleex.ru/fullchain.pem;
  ssl_certificate_key /etc/letsencrypt/live/qleex.ru/privkey.pem;
  return 301 https://qleex.com$request_uri;
}
```

For Method 2 you need separate Let's Encrypt cert for qleex.ru
(`certbot --nginx -d qleex.ru -d www.qleex.ru`), AND DNS A records
on qleex.ru pointing at our VM IP.

Default: Method 1 if registrar supports.

### Step 6 — Let's Encrypt issuance

Once DNS for `qleex.com` resolves to our VM IP (verify with
`dig +short qleex.com`):

```bash
sudo certbot --nginx \
  -d qleex.com -d www.qleex.com \
  -d api.qleex.com -d master.qleex.com -d admin.qleex.com \
  -d support.qleex.com -d mta-sts.qleex.com \
  --email privacy@qleex.com \
  --agree-tos --no-eff-email
```

Auto-renewal cron is part of certbot's install (already configured at
`/etc/cron.d/certbot`).

### Step 7 — smoke test

```bash
# From an off-VM host (laptop, CI):
bash deploy/scripts/smoke-test.sh

# Specific checks:
dig +short qleex.com                    # → <vm-ip>
dig +short api.qleex.com                # → <vm-ip>
dig +short status.qleex.com             # → qleex-git.github.io
dig MX qleex.com +short                 # → 10 mx.yandex.net.
dig TXT qleex.com +short | grep spf     # → "v=spf1 include:_spf.yandex.net -all"
dig TXT _dmarc.qleex.com +short         # → "v=DMARC1; p=none..."
dig TXT _mta-sts.qleex.com +short       # → "v=STSv1; id=..."

# Browser (no cache!):
# https://qleex.com           → 200, frontend renders
# https://api.qleex.com/actuator/health/liveness → {"status":"UP"}
# https://master.qleex.com    → 200, master cabinet
# https://admin.qleex.com     → 401 (unauth) — expected
# https://qleex.ru            → 301 → https://qleex.com
```

### Step 8 — register postmaster + monitoring

After DNS is live:
- Sign up at Google Postmaster Tools, Yandex Postmaster, Mail.ru
  Postoffice (per `docs/email-deliverability-checklist.md`).
- Add UptimeRobot monitors for the 5 hostnames per
  [`upptime/.upptimerc.yml.template`](../../deploy/upptime/.upptimerc.yml.template).
- Set up DNS-record monitoring per
  [`runbooks/dns-monitoring.md`](../runbooks/dns-monitoring.md).

## Map results to env vars

DNS doesn't directly populate env vars, but it activates these:

| Becomes useful | When |
|---|---|
| `APP_CLIENT_BASE_URL=https://qleex.com` | After Step 7 succeeds |
| `APP_MASTER_BASE_URL=https://master.qleex.com` | Same |
| `APP_ADMIN_BASE_URL=https://admin.qleex.com` | Same |
| `TBANK_NOTIFICATION_URL=https://api.qleex.com/api/v1/webhooks/tbank` | After Step 7 + cert issued |
| `TELEGRAM_CLIENT_MINI_APP_URL=https://qleex.com` | After Step 7 (Telegram caches for 10 min) |

## Common pitfalls

- **Old TTL still resolving**: forgot Step 1 (drop TTL ahead of
  cutover) → users keep hitting old IP for hours. Mitigation:
  Cloudflare in front for emergencies, but adds complexity.
- **NS change takes longer than DNS records**: registrar NS
  propagation is 24-48h globally; resolvers in some networks may
  hold the old NS for that whole window. Plan cutover at low-traffic
  time.
- **Let's Encrypt http-01 fails**: nginx `location /.well-known/
  acme-challenge/` must be reachable from the public internet
  BEFORE running certbot. Verify with
  `curl http://qleex.com/.well-known/acme-challenge/test` — should
  return 404 (not connection-refused, which means firewall blocks).
- **mta-sts subdomain forgotten**: if `_mta-sts.qleex.com` TXT exists
  but `mta-sts.qleex.com` HTTP is 503, MTA-STS resolvers fail open
  but log it. Verify https://mta-sts.qleex.com/.well-known/mta-sts.txt
  returns the policy file.
- **Certbot rate-limit (50 certs/week per registered domain)**: if
  you re-issue too often during testing, Let's Encrypt 503s for
  ≤7 days. Use staging environment via `--test-cert` flag during
  testing, then real once.
- **DMARC `p=quarantine` immediately**: don't. Start `p=none`,
  watch reports for 2 weeks, escalate. See email-deliverability
  checklist.

## Rotation

DNS records don't rotate — they evolve. Schedule:
- Quarterly review of `dns-records-template.txt` vs live records.
- Annually: bump security.txt Expires + revisit MTA-STS `id=`.
- DKIM key rotation per Yandex 360 cycle (we don't initiate; Yandex
  may rotate periodically; track via `dig` + Postmaster Tools).

## See also

- [`docs/dns-records-template.txt`](../dns-records-template.txt)
- [`docs/email-deliverability-checklist.md`](../email-deliverability-checklist.md)
- [`docs/runbooks/dns-monitoring.md`](../runbooks/dns-monitoring.md)
- [`infra/terraform/modules/dns/README.md`](../../infra/terraform/modules/dns/README.md)
