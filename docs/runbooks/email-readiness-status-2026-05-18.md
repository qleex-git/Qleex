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
