# Ops checklists

Step-by-step external-service setup walkthroughs. Each checklist:
- Lists pre-flight requirements (what you need before clicking)
- Walks through every screen / form / dialog you'll see
- Maps result values to the env var name they belong in
- Notes verification + common pitfalls

Use these when bootstrapping prod for the first time, OR when
re-creating after a disaster. They are the operator's runtime
companion to `docs/runbooks/disaster-recovery.md`.

## Index

### Phase 0 — Pre-launch blockers (P0)

| Checklist | I-block | What you walk away with |
|---|---|---|
| [`tbank-merchant-onboarding.md`](tbank-merchant-onboarding.md) | I27-1 | TerminalKey + Password + NotificationURL whitelist on the merchant cabinet |
| [`botfather-bots.md`](botfather-bots.md) | I27-2/3 | Two bot tokens (`@QleexBot`, `@QleexProBot`) + WebApp URLs |
| [`yandex-cloud-bootstrap.md`](yandex-cloud-bootstrap.md) | I16 + I27-4 + I27-6 | VM + Managed PG + Managed Redis + S3 + Lockbox + KMS |
| [`yandex-mail-smtp.md`](yandex-mail-smtp.md) | I27-5 | `noreply@qleex.com` + DKIM key + app password |
| [`dns-cutover.md`](dns-cutover.md) | SD-12 + I26-5 | All A/CNAME/MX/TXT records live, qleex.ru → 301 → qleex.com |

### Phase 1 — Launch day (P1)

| Checklist | I-block | What you walk away with |
|---|---|---|
| [`cloudflare-turnstile.md`](cloudflare-turnstile.md) | I27-7 | Site key + Secret key |
| [`sentry-project.md`](sentry-project.md) | I27-8 | DSN + auth token |
| [`smsc-ru-account.md`](smsc-ru-account.md) | I27-9 | API key + sender approved |
| [`tg-gateway.md`](tg-gateway.md) | I27-10 | API token (separate from bot tokens) |
| [`dadata-token.md`](dadata-token.md) | I27-13 | API token for address autocomplete |
| [`ga4-setup.md`](ga4-setup.md) | I27-14 | Measurement ID + frontend env wired |

### Phase 2 — First month (P2)

| Checklist | I-block | What you walk away with |
|---|---|---|
| [`google-oauth.md`](google-oauth.md) | I27-11 | OAuth Client ID |
| [`apple-oauth.md`](apple-oauth.md) | I27-12 | Service ID |

### Contracts & vendor due diligence (P0)

| Checklist | I-block | Outcome |
|---|---|---|
| [`qrator-waf.md`](qrator-waf.md) | I31 | DDoS protection contract + DNS cutover plan |
| [`pentest-bug-bounty.md`](pentest-bug-bounty.md) | I48 | Pentest engagement + bug-bounty programme live |

## Format

Every checklist follows this skeleton:

```markdown
# <Service> setup

**I-block**: I-NN-X
**Effort**: <30min / 1h / days>
**Pre-requisites**: <list>
**Cost**: <free / $X/mo / contract>

## Pre-flight

What to have ready before opening the service's portal.

## Walkthrough

Numbered steps with the EXACT button text / form field / URL fragment
you'll see. No "configure as appropriate" hand-waving.

## Map results to env vars

Table: portal label → `.env.prod` key.

## Verification

How to prove the integration works. Usually a curl + a backend log line.

## Common pitfalls

Things that bit ops the first time we did this.

## Rotation

When and how to rotate the credential. Cross-link to `docs/secrets-rotation.md`.
```

## When you complete one

- Tick the corresponding I-block in `infra-plan.md`.
- Save the result values to Lockbox (NOT to `terraform.tfvars` in
  git, NOT to `.env.prod` on the VM as the source of truth — Lockbox
  is the canonical store; everything else is rendered from it).
- Update this README's index with the date completed if the
  checklist required iteration / vendor approval.

## See also

- [`infra-plan.md`](../../.claude/projects/.../infra-plan.md) — overall launch tracker (memory)
- [`secrets-rotation.md`](../secrets-rotation.md) — what to do after onboarding when credentials need to rotate
- [`runbooks/disaster-recovery.md`](../runbooks/disaster-recovery.md) — re-running these checklists during DR
