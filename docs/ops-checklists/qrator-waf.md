# Qrator Labs — DDoS protection contract

**I-block**: I31
**Effort**: contract negotiation 2-4 weeks; DNS cutover 1-2 hours
**Pre-requisites**: registered legal entity, prod stack live with nginx-side hardening (Batch 7) already deployed as fallback
**Cost**: ~25 000-80 000 ₽/month depending on tier; Qrator Lite vs Standard vs Premium

Qrator is the РФ-market option for L3-L7 DDoS protection. Yandex
Cloud's baseline DDoS Protection on Elastic IP covers L3/L4 for
free; Qrator adds L7 (HTTP-flood, slowloris, scraper) and 24/7 SOC.

## Pre-flight

- [ ] Decide tier:
      - **Lite** (~25k ₽/mo) — basic L3/L4, DNS, no L7 WAF — baseline
      - **Standard** (~50-80k ₽/mo) — adds L7 WAF, JS challenge, bot
        detection — recommended for prod from day 1
      - **Premium** (200k ₽/mo+) — dedicated SOC, custom rules — at scale
- [ ] Decide on DNS-tier vs proxy-tier:
      - **DNS** — Qrator returns clean IPs via filtering DNS; cheaper, less
        latency, but doesn't protect against direct-IP attacks if attacker
        knows our origin.
      - **Proxy** — Qrator routes all traffic through their POPs; absolute
        protection but adds ~10-30ms latency.
- [ ] Whitelist of admin IPs for emergency direct-origin access.
- [ ] Internal stakeholder for SOC escalation contact (DPO + ops lead).

## Walkthrough

### Step 1 — initial outreach

1. Email `sales@qrator.net` OR call +7 495 989 9785.
2. Provide:
   - Company details (ИНН, ОГРН, рег. адрес)
   - Approximate baseline traffic (RPS, ГБ/сутки)
   - Domains to protect: `qleex.com`, `api.qleex.com`,
     `master.qleex.com`, `admin.qleex.com`, `support.qleex.com`
   - Current hosting (Yandex Cloud)
3. Qrator sales returns a tier recommendation + price quote within
   1-3 business days.

### Step 2 — contract sign

Standard РФ-market services contract (договор оказания услуг).
Review with legal counsel. Pay attention to:
- SLA: response time on incidents (~15 min for Standard, 5 min for Premium)
- Termination clause (typically 30 days)
- Data sharing — Qrator processes traffic in clear text (we can't
  E2E encrypt past them); list them as a subprocessor in DPAs
  (`docs/legal/dpa-template.md` Annex B).

### Step 3 — technical onboarding

After contract sign, Qrator engineer schedules a kickoff call.
They walk through:

1. Traffic capture: send them tcpdump / cloudflare-style logs from
   a 24h normal-day window for tuning.
2. Custom rules: tell them about `/api/v1/admin/*` country
   restrictions, `/api/v1/webhooks/tbank` IP allowlist (already
   enforced backend-side, but they can pre-filter).
3. Whitelist Qrator's egress IPs in our security group (so they
   can reach origin), AND blacklist all-other-IPs after cutover
   (so attackers can't bypass Qrator).

### Step 4 — DNS cutover (DNS-tier) OR origin reconfigure (proxy-tier)

**DNS-tier** (preferred for first launch):
1. Update A records to point at Qrator's filtering IP.
2. Origin IP stays the same; Qrator forwards filtered traffic to it.
3. Tighten security group: ingress 80/443 from `qrator-egress-cidrs/N`
   only.

**Proxy-tier**:
1. Same as above.
2. Plus: TLS termination moves to Qrator. We re-issue Let's Encrypt
   certs OR provide our certs to Qrator (latter required for prod —
   self-issued in their dashboard).
3. Backend nginx becomes plain HTTP behind Qrator (`X-Forwarded-*`
   from Qrator → nginx → backend).

### Step 5 — verification week

For 7 days post-cutover, monitor:
- Latency: should not spike >+20ms p99.
- Error rate: should not change (Qrator should pass clean traffic).
- Block rate dashboard in Qrator console: legitimate users should
  not appear in blocks. If they do, tune rules with Qrator support.

## Map results to env vars

DDoS protection doesn't affect application env, but updates infra:

| Where | What changes |
|---|---|
| DNS records (`environments/prod/dns.tf`) | A records → Qrator IPs |
| VM security group | ingress 80/443 from Qrator CIDRs only |
| nginx config | `set_real_ip_from <qrator-cidrs>` + `real_ip_header X-Forwarded-For` |

## Verification

```bash
# 1. Traffic flows through Qrator (visible in their dash + ours)
curl -v https://qleex.com/ 2>&1 | grep -i "via\|x-qrator"
# Expected: response headers include X-Qrator-* or similar markers.

# 2. Origin IP not directly reachable
curl --resolve qleex.com:443:<vm-direct-ip> -v https://qleex.com/
# Expected: connection refused (because security group blocks
# non-Qrator ingress).

# 3. Real client IP preserved at backend
docker compose logs -f backend | grep "X-Forwarded-For"
# Expected: X-Forwarded-For chain showing real client → Qrator → us.

# 4. Latency probe
ab -n 100 -c 10 https://qleex.com/  # Apache Bench p99 vs pre-Qrator baseline
```

## Common pitfalls

- **Origin IP leaked via subdomain bypass**: if `direct.qleex.com`
  resolves to origin without Qrator, attackers find it via DNS
  enumeration. Solution: keep ALL public subdomains behind Qrator,
  use access-controlled VPN for ops-only DNS records.
- **Cert issuance during proxy-tier**: Let's Encrypt http-01 fails
  if Qrator intercepts. Use DNS-01 challenge OR have Qrator provision.
- **Real-IP regression**: nginx logs show Qrator IP instead of
  client IP if `set_real_ip_from` not configured. Backend rate-
  limiting + audit IPs become useless. Test thoroughly.
- **Yandex SG rule limit**: YC security groups cap at 50 rules.
  Qrator publishes ~12 egress CIDRs; comfortable but watch as
  Qrator scales.
- **Dual-WAF interaction**: if you also enable ModSecurity CRS
  (Batch 7 modsecurity-crs.docker-compose.yml.example), rule sets
  may overlap and double-block legit traffic. Pick one for the
  L7-WAF layer (recommended: Qrator's WAF only).

## Contract review checklist

- [ ] Indemnification clause covers their false-positive blocks
- [ ] SLA penalties (typically % of monthly fee) for missed
      response time
- [ ] Right to audit Qrator's security posture annually
- [ ] Subprocessor obligation: Qrator must list THEIR
      subprocessors (e.g. their cloud provider)
- [ ] Data residency: confirm RU-only handling (152-ФЗ)

## See also

- [`docs/runbooks/payments-failing.md`](../runbooks/payments-failing.md) — DDoS/L7-flood incident handling
- [`deploy/nginx/qleex.conf.hardened`](../../deploy/nginx/qleex.conf.hardened) — pre-Qrator defence layer
- Qrator: https://qrator.net/
