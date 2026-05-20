# Cloudflare IP ranges (F26 trusted-proxy allowlist)

Captured 2026-05-21 from official Cloudflare sources.

## Verification: qleex.com is fronted by Cloudflare

```
$ dig NS qleex.com +short
joan.ns.cloudflare.com.
johnathan.ns.cloudflare.com.

$ dig A qleex.com +short
172.67.170.72
104.21.63.78
```

Both resolved IPs are in Cloudflare ranges (104.16.0.0/13 and 172.64.0.0/13).

## IPv4 ranges (15 prefixes, global)

```
173.245.48.0/20
103.21.244.0/22
103.22.200.0/22
103.31.4.0/22
141.101.64.0/18
108.162.192.0/18
190.93.240.0/20
188.114.96.0/20
197.234.240.0/22
198.41.128.0/17
162.158.0.0/15
104.16.0.0/13
104.24.0.0/14
172.64.0.0/13
131.0.72.0/22
```

Source: https://www.cloudflare.com/ips-v4

## IPv6 ranges (7 prefixes, global)

```
2400:cb00::/32
2606:4700::/32
2803:f800::/32
2405:b500::/32
2405:8100::/32
2a06:98c0::/29
2c0f:f248::/32
```

Source: https://www.cloudflare.com/ips-v6

## RU subset note

Cloudflare does **not publish a RU-specific subnet list publicly.** Their Anycast network routes RU traffic to whichever edge is closest, which may be inside RU (Moscow, St-Petersburg edges exist) or outside (Helsinki, Frankfurt fallback). All 22 ranges (15 v4 + 7 v6) могут серве RU traffic.

**Implication for F26:** trusted-proxy allowlist = the full 22-range list. No RU-specific narrowing is possible без more info from Cloudflare enterprise account.

## F26 implementation (Wave 8)

Backend NOT needed — F26 is about frontend Next.js middleware reading `cf-connecting-ip`. Implementation:

```ts
// src/lib/server/bff-security.ts (Wave 8 update)
const CF_IPV4_RANGES = [
  '173.245.48.0/20',
  '103.21.244.0/22',
  // ... (all 15 ranges)
]
const CF_IPV6_RANGES = [
  '2400:cb00::/32',
  // ... (all 7 ranges)
]

function isCloudflareIp(ip: string): boolean {
  // CIDR membership check (use 'ipaddr.js' or inline impl)
}

export function resolveClientIp(req: NextRequest): string {
  const sourceIp = req.headers.get('x-real-ip') ?? req.headers.get('host') ?? 'unknown'

  // Trust cf-connecting-ip only if the request reached us through Cloudflare
  // (sourceIp = Cloudflare edge IP)
  if (isCloudflareIp(sourceIp)) {
    const cf = req.headers.get('cf-connecting-ip')?.trim()
    if (cf) return cf
  }

  // Local dev/non-prod: accept x-real-ip от Nginx
  if (process.env.NODE_ENV !== 'production') {
    const real = req.headers.get('x-real-ip')?.trim()
    if (real) return real
  }

  // Refuse to trust XFF in production unless we can verify upstream proxy
  return 'unknown-untrusted'
}
```

## Risk: RU corporate networks blocking Cloudflare

Per audit, some RU corporate networks/ASNs block Cloudflare endpoints. This affects:
- Turnstile (Cloudflare service) — F11 break-glass path mandatory (already в Wave 7)
- Site availability itself — Cloudflare's own concern, monitoring via UpTime checks

Document in `staff-auth-recovery.md` runbook (Wave 7).

## Update frequency

Cloudflare publishes range updates rarely (years between changes). Static allowlist OK; schedule yearly review (next 2027-Q1 alongside `security.txt` Expires bump from MEMORY).
