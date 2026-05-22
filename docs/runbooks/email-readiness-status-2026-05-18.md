# Email readiness — preflight status as of 2026-05-18

Snapshot of `deploy/scripts/check-email-dns.sh qleex.com` +
`deploy/scripts/check-email-campaigns-readiness.sh staging` against the
current infrastructure state. Captured during Phase 6.7 of the
react-email migration (ADR 0012). Updated alongside this commit so
operators have a single-source-of-truth for what's wired vs what's still
on the to-do list.

## DNS preflight — `check-email-dns.sh qleex.com`

Executed from Mac via `dig +short @1.1.1.1`. Resolver-side state is what
external mail providers (Gmail / Yandex Mail / Mail.ru) would see.

| Check | Status | Note |
|---|---|---|
| DKIM `selector1._domainkey.qleex.com CNAME` | ✗ | Not provisioned — pending operator `tofu apply` (Windows-side per CLAUDE.md TEMP). Postbox `Easy DKIM` generates three CNAME records during identity verification. |
| DKIM `selector2._domainkey.qleex.com CNAME` | ✗ | Same — provisioned together with selector1. |
| DKIM `selector3._domainkey.qleex.com CNAME` | ✗ | Same. |
| SPF | ✓ | `v=spf1 redirect=_spf.yandex.net` — covers Postbox sends through Yandex's authorized-sender list. (Phase 6.7 fix: script now accepts `redirect=` form per RFC 7208 §6.1; previously false-flagged this valid SPF as missing Postbox include.) |
| DMARC `_dmarc.qleex.com TXT` | ✗ | Not published. Phase 6.7 prerequisite: minimum `v=DMARC1; p=quarantine; rua=mailto:dmarc@qleex.com`. |
| MTA-STS `_mta-sts.qleex.com TXT` | ✗ | Not published. Required by Gmail Bulk Sender 2024 (now permanent Nov 2025) per `~/.claude/rules/common/email-templating.md`. |
| TLS-RPT `_smtp._tls.qleex.com TXT` | ✗ | Same — required for failure reporting. |
| BIMI `default._bimi.qleex.com TXT` | ⚠ | Optional; not published. Gmail/Yahoo brand-logo display will not work until BIMI + VMC. Acceptable in early rollout — track as a marketing post-launch item. |

**Verdict**: DNS is **not ready** for Postbox cutover. Seven required
records missing. All are Windows-side `tofu apply` work — Mac cannot
provision Yandex Cloud / DNS resources per ops topology. The fix is
operator-led, not a code task; this audit confirms the script correctly
detects the missing-state and gates the cutover.

**Next operator step**: from Windows-side ops, run
`tofu apply` against the `email-dns` module (when it exists; the
module may need authoring as part of `infra-plan.md`'s I46 host setup).

## Campaigns readiness — `check-email-campaigns-readiness.sh staging`

NOT executed from Mac. Required tooling per checks 3-9:
- `yc` CLI (Lockbox access) — installed on Mac but profile not configured per CLAUDE.md TEMP.
- `aws` CLI with `qleex-postbox` profile — Mac install present (per MEMORY.md `infra-state-2026-05-06`) but profile not auth'd.
- `ADMIN_TOKEN` env var — would need a staging admin JWT.
- `GRAFANA_API_TOKEN` env var — staging Grafana token.
- `PROMETHEUS_BASIC_AUTH` env var — staging Prometheus auth.

Mac is intentionally code-only per CLAUDE.md TEMP. Windows-side operator
runs the readiness probe against staging once infra is provisioned.

### Phase 6.7 script extensions

The readiness script was extended in this commit with three new checks
that align with the Phase 6.3 / 6.6 work just landed:

**11. ADR 0012 — email engine config alignment**: verifies `EMAIL_ENGINE`
in Lockbox matches the current migration-phase expectation. Default
expectation = `mjml` (Phase 0-3 baseline). Operator overrides via
`EXPECTED_EMAIL_ENGINE=react_email` env var post-cutover.

**12. ADR 0012 §Phase 6.3 — synthetic-template monitor**: verifies the
combined state of `EMAIL_SYNTHETIC_ENABLED` + `EMAIL_SYNTHETIC_RECIPIENT`
in Lockbox. The boot validator
([EmailSyntheticStartupValidator]) throws on `enabled=true` + blank
recipient — this check catches the misconfiguration before deploy
rather than at boot.

**13. Prometheus rule group**: confirms `email-synthetic-*` rule groups
(shipped in `deploy/monitoring/prometheus/rules/email-synthetic.yml`)
loaded after Phase 6.3.

## Required operator work before Phase 3 cutover

Sorted by criticality, all Windows-side:

1. **Postbox identity verification + DKIM provisioning** for `qleex.com`.
2. **DMARC publication** at `v=DMARC1; p=quarantine; rua=mailto:dmarc@qleex.com`.
3. **MTA-STS + TLS-RPT publication** + HTTPS policy file at
   `https://mta-sts.qleex.com/.well-known/mta-sts.txt`.
4. **Lockbox secrets** (per `secrets-storage-and-rotation.md` MEMORY.md):
   - `UNSUBSCRIBE_HMAC_SECRET` (already required for §11.5).
   - `EMAIL_SYNTHETIC_ENABLED=true` + `EMAIL_SYNTHETIC_RECIPIENT=<engineering mailbox>`.
   - `EMAIL_COMPONENTS_TOKEN` (per Phase 5).
   - `EMAIL_ENGINE=mjml` (or omit, defaults to mjml) until cutover; flip
     to `react_email` AT cutover commit.
5. **Provision `synthetic@qleex.com`** (or chosen engineering-controlled
   mailbox). Must be distinct from `canary@qleex.com`.
6. **Postbox transactional-untracked + transactional-tracked config sets**
   (already documented in `docs/runbooks/postbox.md`).
7. **Re-run** both preflight scripts against staging from Windows once
   the above are provisioned. Exit code 0 on both is the gate to flip
   `EMAIL_CAMPAIGNS_ENABLED=true` AND/OR the Phase 3 engine cutover.

## Living document

Update this file in-place when individual rows flip ✗ → ✓. Phase 4 of
the migration deletes it.

---

## Windows-side punch list (added 2026-05-20)

After `mac-dev → master` FF-merge today (Qleex `bc46d06..355e271`,
qleex-web `7f0561e..95bd4b7`) the operator-side work is the only thing
left between the current state and a clean prod release. Listed in
strict execution order — each step blocks the next.

### Status of pre-existing prerequisites

| Item | Status | Note |
|---|---|---|
| `EMAIL_COMPONENTS_TOKEN` PAT in `qleex-git/Qleex` secrets | ✓ Set 2026-05-19 | fine-grained PAT, Contents:Read on `qleex-git/email-components`. Verify via `gh secret list -R qleex-git/Qleex \| grep EMAIL_COMPONENTS_TOKEN`. |
| `EMAIL_COMPONENTS_TOKEN` PAT in `qleex-git/qleex-web` secrets | ✓ Set 2026-05-19 | Same PAT. |
| `mac-dev` merged to `master` (both repos) | ✓ 2026-05-19 | Pure FF, no merge commit. |
| `next` bumped to ^16.2.6, all transitive CVEs closed in `qleex-web` | ✓ 2026-05-19 | `npm audit` was clean before push; Dependabot rescanned post-merge and auto-closed all 14 alerts. |
| **v2k visual roll-out — all 34 templates** | ✓ 2026-05-22 | Closed in commits `1703d6f` (Phase 1-3 + primitives) + `652418e` (Phase 4 booking lifecycle) + `7dce92b` (Phase 5 + account-locked) + `16c1ee1` (preview tooling). See [`email-v2k-motif`](../../../../.claude/projects/C--Users-accfo-IdeaProjects-Qleex/memory/email-v2k-motif.md) memory + the 68 RU+EN preview HTMLs in `build/email-previews/`. |
| **Mac-side DNS (DMARC + MTA-STS + TLS-RPT)** | ✓ 2026-05-22 | Published via Cloudflare API (qleex.com NS = Cloudflare, NOT Yandex). DKIM CNAMEs remain blocked on Postbox identity (Step 2 below). Verify with `bash deploy/scripts/check-email-dns.sh qleex.com`. Note: `publish-dns-cloudflare.sh` re-bumps the MTA-STS policy `id=` on each run due to the embedded `date +%Y%m%d%H%M` — this is timestamp noise (policy body is unchanged), not a real drift; safe to skip unnecessary re-runs. |

### Step 0 — UNBLOCK GitHub Actions billing (CRITICAL, blocks everything)

All post-merge workflow runs (Backend CI, Deploy Scripts, E2E, release-please)
failed with the identical message:

> *"The job was not started because recent account payments have failed
> or your spending limit needs to be increased. Please check the
> 'Billing & plans' section in your settings"*

Until billing is restored, **nothing runs**: no release-please tag, no
deploy, no Dependabot PR auto-merge. Same root cause as the `docs/openapi.json`
regen blocker noted in `MEMORY.md`.

From Windows (or any browser logged into `risandkiss`):

1. https://github.com/settings/billing/payment_information — update card / pay outstanding invoice.
2. https://github.com/settings/billing/spending_limit — verify Actions spending limit is non-zero for both `qleex-git/Qleex` and `qleex-git/qleex-web` (org-owned repos use the org billing page: https://github.com/organizations/qleex-git/billing).
3. Re-run the failed workflows:
   ```bash
   gh run rerun -R qleex-git/Qleex --failed --workflow="Backend CI"
   gh run rerun -R qleex-git/Qleex --failed --workflow="Deploy Scripts"
   gh run rerun -R qleex-git/qleex-web --failed --workflow="E2E Tests"
   gh run rerun -R qleex-git/qleex-web --failed --workflow="release-please"
   ```

### Step 1 — Drain Dependabot PR backlog (after Step 0)

Once CI can run, two newly-opened auto-PRs need merging to close the
last 2 active alerts on Qleex backend:

```bash
gh pr list -R qleex-git/Qleex -A app/dependabot              # confirm #15 + #16 visible
gh pr merge 15 -R qleex-git/Qleex --auto --squash            # esbuild + tsx
gh pr merge 16 -R qleex-git/Qleex --auto --squash            # prismjs + @react-email/components
```

12 older Dependabot PRs from March-April (`#1`-`#13`, gradle + actions
bumps) are also stuck behind the billing gate. Sweep them after the
above two land cleanly:

```bash
gh pr list -R qleex-git/Qleex -A app/dependabot --json number,title
# Inspect each diff; cherry-pick safe ones via:
gh pr merge <N> -R qleex-git/Qleex --auto --squash
```

After this step, Qleex Dependabot alert count goes from 3 → 1 (only
`#2 html-minifier` remains, intentionally open until Phase 4 retire).

### Step 2 — Postbox DNS provisioning (the original §"Required operator work" list above)

Re-execute the seven items in §"Required operator work before Phase 3
cutover" above. Specifically, items 1-6 require `tofu apply` and
Yandex Cloud auth which only the Windows machine has set up. After
each tofu apply, re-run:

```bash
bash deploy/scripts/check-email-dns.sh qleex.com               # expect 0 exit code
bash deploy/scripts/check-email-campaigns-readiness.sh staging # expect 0 exit code
```

Both must exit 0 before Step 3.

### Step 3 — react-email Phase 1.5 GATE (84-cell cross-client matrix)

Per `react-email-migration-progress.md` MEMORY.md. From any machine
that can run a browser + the dev server:

```bash
bash deploy/scripts/preview-rx-pilots.sh                      # serves the 3 pilot templates locally
```

Fill the 84-cell matrix at `docs/runbooks/email-rx-phase1-gate.md`
across 7 mail clients × 3 templates × 2 locales × 2 image toggles.
Pass-all → proceed to Step 4. Fail → ADR 0012 off-ramp (revert to MJML
defaults).

### Step 4 — Phase 3 cutover commit (engine flip)

**Pre-commit gate**: Steps 0+1+2+3 must be done. `bash deploy/scripts/check-email-dns.sh qleex.com` AND `bash deploy/scripts/check-email-campaigns-readiness.sh staging` BOTH exit 0. Phase 1.5 84-cell matrix in `email-rx-phase1-gate.md` fully passes.

**Precise diff** (apply to `src/main/resources/application-prod.yml` — under the existing `email:` block, alongside `campaigns:` and `synthetic:`):

```diff
   email:
+    # ADR 0012 §Phase 3 cutover — flip default engine from mjml (base default) to
+    # react_email. The base `application.yml` ${EMAIL_ENGINE:mjml} fallback stays
+    # in place for non-prod profiles. To roll back fast: change one word here OR
+    # set EMAIL_ENGINE=mjml in Lockbox (config-server reload, no redeploy).
+    engine: react_email
     campaigns:
       allowed-image-hosts: ${EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS:qleex.com,cdn.qleex.com}
```

**Staging first** (recommended): add the same line to `application-staging.yml` in a separate commit one week before the prod flip. Watch the `email-migration-soak-status` Grafana panel on staging for divergence from MJML baseline. Promote to prod only if zero unexpected divergences.

**Alternative — env-var route** (no code commit): set `EMAIL_ENGINE=react_email` in Lockbox `qleex-backend-prod` secret. Spring config-server reload picks it up on next pod restart. Use this for tactical / hotfix flips; the YAML commit is the auditable form for the planned cutover.

Push + deploy + watch `email-migration-soak-status` Grafana panel for
14 days (Step 5 gate).

### Step 5 — Phase 4 retire (MJML toolchain delete, T+14d after Step 4)

```bash
bash deploy/scripts/phase4-mjml-retire.sh --dry-run           # review diff
bash deploy/scripts/phase4-mjml-retire.sh                     # apply
```

This step closes Dependabot `#2 html-minifier` permanently (the dep is
removed from `package.json`). Also closes pre-existing transitive
risks from MJML's dep tree (path traversal CVE in `mj-include`,
ReDoS in `html-minifier`).

### Step 6 — Phase 4b retire (engine-flag plumbing delete, T+30d after Step 5)

```bash
bash deploy/scripts/phase4b-engine-flag-retire.sh             # deletes EmailEngineFlag + AuditEmitter + migration controller + Grafana dashboard
```

Multi-line Kotlin edits flagged in the script's operator-checklist
must be done by hand (script lists them) due to 30-day code-drift risk.

### Step 7 — Close ADR 0012, archive scaffolding

When Steps 0-6 are all done (typically Step 4 + 14d soak + Step 5 + 30d soak + Step 6 = T+44d minimum from cutover):

1. **ADR status**: update `docs/adr/0012-react-email-migration.md` header
   from `status: Accepted (active migration)` → `status: Accepted (closed)`.
   Add a closing note referencing the cutover commit + soak window + retire commits.
2. **Delete this readiness file**: `git rm docs/runbooks/email-readiness-status-2026-05-18.md`.
3. **Delete Phase 6.3 scaffolding checks** in `deploy/scripts/check-email-campaigns-readiness.sh`:
   - Check 11 (ADR 0012 email engine config alignment)
   - Check 12 (ADR 0012 §Phase 6.3 synthetic-template monitor presence)
   - Check 13 (Prometheus rule group `email-synthetic-*`)
4. **Delete `EXPECTED_EMAIL_ENGINE` env-var support** from the readiness script
   (only useful during migration).
5. **Delete Phase 6.6 boot-time emitter** if not already done by Step 6:
   `src/main/kotlin/com/qleex/notifications/content/EmailEngineAuditEmitter.kt`
   (Phase 4b retire script handles most of this; double-check).
6. **Update `MEMORY.md`** — remove the ADR 0012 / react-email-migration entries
   since the migration is closed. Keep [[email-v2k-motif]] (design system stays)
   and [[email-preview-tooling]] (tools stay useful for future template work).
7. **Update CLAUDE.md** — remove the "Email templating — shared package (added
   2026-05-18, ADR 0012 Phase 5)" preamble or update it to reflect post-cutover
   reality.

### Rollback escape hatch

If anything between Step 4 and Step 5 destabilises prod:

```yaml
# Single line in application-prod.yml, no redeploy needed if config-server reload is wired:
app:
  email:
    engine: mjml      # back to baseline; both engines coexist until Step 5
```

Per-template granular rollback documented in
`docs/runbooks/email-engine-cutover.md`.
