# support.qleex.com deploy status (F27 gate)

Captured 2026-05-21.

## Status: PARTIALLY READY — F27 deferred

| Layer | Status | Evidence |
|---|---|---|
| Backend CORS allowlist | ✅ Configured | `application-prod.yml:85,89` includes `support.qleex.com` |
| TLS cert bootstrap script | ✅ Includes | `deploy/scripts/cert-bootstrap.sh:53` lists `support.qleex.com` |
| Terraform variables | ✅ Configured | `infra/terraform/environments/prod/variables.tf:64` |
| Frontend CSP connect-src | ✅ Includes | `src/middleware.ts:94` |
| Frontend host policy (`routes.ts`) | ❌ **DEFERRED** | `src/lib/routes.ts:6-9` says "Support host policy will be added when support.qleex.com is ready" |
| Frontend `dev-passthrough` ветка | ⚠️ active | `src/lib/routes.ts:479` falls through `support` to `next` (no policy) |
| DNS A record | ❌ **NOT RESOLVING** | `dig +short support.qleex.com` returns empty (baseline `qleex.com` resolves) |
| Production deployment | ❌ Not deployed | По логике DNS — пока host не настроен в Cloudflare DNS |

## F27 (Wave 8) decision

**Skip in Wave 8.** Создание `SUPPORT_POLICY` без DNS deploy = dead code, может misroute если кто-то set host header manually.

Insert into Wave 8 commit body: `F27 deferred — support.qleex.com infra present (CORS + cert + CSP) but DNS A record not configured; SUPPORT_POLICY waits on DNS deploy ticket`.

Annotate F27 в audit doc:
```
F27 — [DEFERRED: support.qleex.com DNS not configured per Wave 0 baseline 2026-05-21]
```

Создать backlog item: "Add DNS A record для support.qleex.com → infra team task → then Wave 8.1 ships SUPPORT_POLICY".

## DNS commands for re-check

```bash
dig +short support.qleex.com           # should return IP when ready
dig +short qleex.com                   # baseline (currently 104.21.63.78, 172.67.170.72)
curl -sI https://support.qleex.com     # should return 200 or middleware redirect when DNS+TLS ready
```
