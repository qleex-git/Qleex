# Qleex Secrets — Operator's Overview

This is the **5-minute orientation** for anyone who needs to touch
production secrets. It does **not** replace the deep procedures —
those live in `docs/secrets-rotation.md`. Read this first to know
which longer doc you actually need.

## What you read for which question

| You need to… | Open this |
|---|---|
| Bootstrap a fresh prod env (first-time install) | This file → "Bootstrap from zero" below |
| Add or change a single env var | [`docs/env.prod.example`](env.prod.example) (full inventory + REQUIRED/OPTIONAL flags) |
| Rotate a specific secret (planned or emergency) | [`docs/secrets-rotation.md`](secrets-rotation.md) (per-secret playbook) |
| Generate a locally-creatable secret | [`deploy/scripts/gen-secrets.sh`](../deploy/scripts/gen-secrets.sh), [`gen-vapid.sh`](../deploy/scripts/gen-vapid.sh) |
| React to a suspected leak | This file → "If a secret leaks" below, then `secrets-rotation.md` + `docs/runbooks/data-breach.md` |
| Understand JWT dual-key rotation | `secrets-rotation.md` → "JWT_SECRET — dual-key rotation" |
| See where each secret lives (Lockbox vs tfvars vs GH Secret) | `secrets-rotation.md` → "Где какой секрет живёт" inventory table |

## Mental model

There are exactly three places a Qleex secret can live:

1. **Yandex Lockbox** (`qleex-${env}-app-env`) — runtime secrets
   consumed by the backend. Deployed by Terraform; backend reads
   them via the env-fetch sidecar at boot.
2. **`terraform.tfvars`** (gitignored, exists only on the operator's
   workstation and CI) — externally-issued secrets that Terraform
   has to push *into* Lockbox (`external_secrets`). Bot tokens,
   T-Bank password, SMTP password, S3 keys live here.
3. **GitHub repository Secrets** — only `YC_SA_JSON_KEY` (the CI
   service-account key Terraform needs to authenticate against
   Yandex Cloud). Nothing else from app runtime is here.

If you ever find an app-runtime secret in any **other** location —
checked-in `application*.yml`, hardcoded in code, an `.env` file in
git — that is a leak. Treat it as one.

## Bootstrap from zero (5 commands)

You're standing up a fresh environment and need every secret
populated for the first time.

```bash
# 1. Generate all locally-creatable secrets to a 0600 file.
#    Produces JWT_SECRET, OTP_PEPPER, DATABASE_PASSWORD, REDIS_PASSWORD,
#    GRAFANA_PASSWORD, PGADMIN_PASSWORD.
bash deploy/scripts/gen-secrets.sh --env-file ./.env.bootstrap

# 2. Generate the VAPID keypair (run ONCE — rotation invalidates every
#    push subscription). Produces VAPID_PUBLIC_KEY, VAPID_PRIVATE_KEY,
#    VAPID_SUBJECT.
bash deploy/scripts/gen-vapid.sh --env-file ./.env.vapid

# 3. Copy the externally-issued values from their source-of-truth into
#    a draft tfvars file:
#      - TELEGRAM_*_BOT_TOKEN  → @BotFather
#      - TBANK_TERMINAL_KEY/PASSWORD  → T-Bank merchant cabinet
#      - SMTP_PASSWORD  → Yandex 360 app password
#      - S3_ACCESS_KEY/SECRET_KEY  → `yc iam access-key create`
#      - SENTRY_DSN  → sentry.io project settings
#      - DADATA_TOKEN  → dadata.ru
#      - TURNSTILE_SECRET_KEY  → Cloudflare Turnstile dashboard
#    Walk-through per service: docs/ops-checklists/*.md

# 4. Paste the combined values into infra/terraform/environments/prod/terraform.tfvars
#    (variable: external_secrets) and the auto-generated ones into the
#    `lockbox_secret_payload` key. tfvars is gitignored — it lives on
#    your workstation only.

# 5. Apply. Terraform pushes everything into Lockbox; backend boot
#    reads from Lockbox via the env-fetch sidecar.
cd infra/terraform/environments/prod
tofu init && tofu apply
```

After step 5, shred the local files:

```bash
shred -u .env.bootstrap .env.vapid
```

The `.env.prod` file mentioned in `docs/env.prod.example` is **only**
for the legacy non-Terraform single-VM path. If you went through
Terraform + Lockbox, you do not need an `.env.prod` on the VM —
backend pulls from Lockbox at boot.

## Inventory (where to look, not what to memorize)

The authoritative inventory is the table at the top of
`secrets-rotation.md` ("Где какой секрет живёт"). Every secret
listed there has:

- a **Where** column → the canonical storage location;
- a **How rotated** column → which procedure to run;
- a **Grace window** column → how long old + new can coexist.

If you're about to write a runbook that mentions a secret name,
**grep that table first** — names drift between code, env vars,
and Lockbox keys, and the table is the single source of truth.

For env var inventory (REQUIRED vs OPTIONAL, defaults, validation
rules), use `docs/env.prod.example`. Every env var consumed by
`application*.yml` should appear there with a sample value or
`<placeholder>`.

## If a secret leaks

The decision tree is short. Pick one signal, then follow the link.

| Symptom | Where to start |
|---|---|
| You committed an actual secret value to git (any branch, any depth) | This file → "Git history with a real secret" below |
| Sentry/Loki spike of `SignatureException` from unfamiliar IPs | `secrets-rotation.md` → "JWT_SECRET" → emergency rotation |
| `STAFF_LOGIN` audit row from an unrecognised IP | `docs/runbooks/data-breach.md` (treat as full account compromise) |
| Bot started sending spam | `secrets-rotation.md` → "TELEGRAM bot tokens" → revoke via @BotFather **first**, then update tfvars |
| `payments_webhook_ip_mismatch_total` rising | `docs/runbooks/payments-failing.md` (T-Bank allowlist drift OR forged source) |
| Unexpected uploads to `qleex-media/portfolio/...` | `secrets-rotation.md` → "S3 (Yandex Object Storage)" → 24h overlap rotation |
| Yandex Cloud audit log shows API calls from a non-deployer IP | `secrets-rotation.md` → "Deployer SA static-access-keys" + "Deployer SA JSON key (CI auth)" |
| Suspected host-level compromise (someone got shell on the VM) | Rotate **everything** in Lockbox + revoke all bot tokens + force-logout all sessions. There is no partial recovery. |

For any of these, also engage `docs/runbooks/data-breach.md` in
parallel — even a single secret leak meets the forensic-preservation
threshold under 152-ФЗ.

## Git history with a real secret

If a real secret value (not a placeholder, not an env reference) was
committed:

1. **Rotate first, purge second.** Anyone who fetched the commit
   already has the value. Rotation is what actually closes the
   exposure; history rewrite just stops the next person from
   downloading it.
2. Identify scope: `git log --all -p -S '<secret>' -- '*.yml' '*.yaml' '*.kt' '*.ts' '*.tsx' '*.json' '*.env*'` — every file/commit that touched the literal.
3. Revoke / regenerate the secret per `secrets-rotation.md`.
4. After the rotation grace window closes, purge with
   `git filter-repo --replace-text expressions.txt` (where
   `expressions.txt` lists the literal patterns). **Coordinate
   force-push** with all collaborators — they must re-clone.
5. Notify GitHub Secret Scanning (it will already have flagged the
   commit; mark as remediated).
6. File a postmortem via `docs/runbooks/postmortem-template.md`.

> **Note (2026-05-05):** an audit confirmed `application-local.yml`
> has been gitignored since `b23dfc1` (Mar 2026) and was never
> tracked. The dev-only placeholder `qleexDefaultSecretKey...
> 32BytesMinimumRequired` lived briefly in `application.yml` and
> was removed in `0cb1a8d` (Apr 2026, fail-secure CRIT-2). No real
> prod secret has ever been in this repository's git history; this
> playbook is preventive, not remedial.

## Detection — what to wire

Most signals in the "If a secret leaks" table above are already
producing data:

- **Sentry** — backend BeforeSendCallback scrubs PII/secrets before
  uploading. Logs `JwtException` / `SignatureException` arrive there.
- **Loki** — JVM stdout via Promtail. Query `{app="qleex-backend"}
  |= "SignatureException"` for the JWT misuse signal.
- **Prometheus** — `payments_webhook_ip_mismatch_total` alerted via
  `deploy/monitoring/prometheus/rules/system.yml`. New
  `audit_chain_tampered_total` (per `system.yml`) for the chain.
- **`audit_events`** — `STAFF_LOGIN`, `OAUTH_LOGIN`, `OTP_VERIFIED`
  rows include masked identifier + IP. Filter directly via SQL.
- **Yandex Cloud Audit Trails** — every API call against the project
  is logged; configure as a Lockbox sink and query in Grafana via
  the Cloud Logging datasource (W5.2 done).

What is **not** wired yet (treat as known gaps, not as missing
steps):

- A canonical `SECRET_ROTATED` audit action — referenced in
  `secrets-rotation.md` § Принципы. **Producer added 2026-05-09**:
  `POST /api/v1/admin/audit/secret-rotated` (ADMIN-only) takes
  `{kind, note?}` and logs an audit event with the rotated_by admin
  user. Use this immediately after `yc lockbox version add` so the
  rotation is on the hash chain. CLI helper:
  `deploy/scripts/log-secret-rotation.sh JWT_SECRET "monthly cadence"`.

`sms_failed_total` — does not exist as a top-level metric; the same
information is already in `otp_delivery_total{provider="smsc_ru",status="failed"}`.
Alert/dashboard authors should use that label-filtered metric instead
of expecting a flat counter. Existing fallback alert
`otp_delivery_fallback_total` (`business.yml`) covers the
SMS-degraded → secondary-channel path.

## See also

- [`docs/secrets-rotation.md`](secrets-rotation.md) — per-secret
  rotation procedures (JWT dual-key, OTP_PEPPER taint, DB / Redis /
  S3 / bot tokens / T-Bank / SMTP / deployer SA / KMS).
- [`docs/env.prod.example`](env.prod.example) — full env var inventory.
- [`docs/runbooks/data-breach.md`](runbooks/data-breach.md) — 152-ФЗ
  breach response (24h РКН, 72h users, forensic preservation).
- [`docs/runbooks/disaster-recovery.md`](runbooks/disaster-recovery.md)
  — full-environment rebuild including secret repopulation.
- [`docs/ops-checklists/`](ops-checklists/) — per-third-party
  setup (T-Bank, BotFather, YC bootstrap, Yandex Mail, Turnstile,
  Sentry, SMSC.ru, TG Gateway, DaData, GA4, OAuth, Qrator, pentest).
