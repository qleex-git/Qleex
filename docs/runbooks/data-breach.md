# Data breach — PII / payment exposure

**Severity default**: SEV1 (legal + regulatory + reputation)
**Owner**: ops on-call + DPO + legal counsel
**Regulatory clocks**: РКН 24h notification, users 72h (152-ФЗ + GDPR-equivalent obligations)

This runbook activates when any of the following is suspected or confirmed:

- Unauthorized access to `audit_events`, `users`, `payments`, `refunds`, `bookings`, `chat_messages`, or `consent_audit` tables
- Leaked S3 object listing of `qleex-media` (avatar/portfolio photos = biometric category in 152-ФЗ)
- Backup tape / cold backup theft or unauthorized download
- Compromised JWT_SECRET / OTP_PEPPER / DB credentials with evidence of use
- Exposure via misconfigured S3 bucket (recall: `enforce_signed_writes` should prevent anonymous PUT — verify)
- Phishing of staff with admin access
- Vulnerability exploitation (e.g. SSRF via image upload pipeline) confirmed exploited

## First 5 minutes (containment)

1. **STOP** — DO NOT delete logs. Forensic preservation overrides cleanup.
2. **Isolate**:
   - If a specific account is compromised → revoke all RT for that user via admin endpoint.
   - If JWT_SECRET is compromised → rotate immediately (`docs/secrets-rotation.md` JWT section). Dual-key window expires old tokens; users re-login.
   - If S3 bucket misconfigured → flip `enforce_signed_writes=true` in Terraform, `tofu apply` → re-deploy bucket policy.
   - If specific endpoint exploited → kill-switch via feature flag if available.
3. **Preserve evidence**:
   ```sh
   # Snapshot current logs (Loki retains 30d but copy now to be safe)
   bash deploy/scripts/preserve-incident-logs.sh --since "<incident-start-time>"
   # Snapshot DB state
   pg_dump -F c -h <pg-host> -U qleex qleex > /var/incident/pg-snapshot-$(date +%s).dump
   # Snapshot audit trail (V25 hash-chained — tampering would show)
   bash deploy/scripts/verify-audit-chain.sh > /var/incident/audit-verify-$(date +%s).txt
   ```
4. **Engage**: notify DPO + legal counsel + leadership BEFORE talking to any external party.

## Diagnose

| Question | Where to look |
|---|---|
| What data was accessed? | `audit_events` filtered by suspect actor / IP; verify chain integrity |
| Over what time window? | First & last suspicious entry timestamps |
| How many users affected? | Distinct user IDs in accessed records — bound estimate |
| Was data exfiltrated (vs just viewed)? | Loki egress — large response sizes, S3 access logs (`bucket=qleex-media`) for unusual download patterns |
| Was payment data touched? | T-Bank handles cards (PCI scope minimized) — we only have OrderId / amount. Check `payments` table access. |

Common evidence queries:
```sql
-- Suspicious access via legitimate session
SELECT actor_id, action, count(*), min(created_at), max(created_at)
FROM audit_events
WHERE created_at > '<incident-start>'
GROUP BY actor_id, action
HAVING count(*) > 1000  -- adjust threshold
ORDER BY count(*) DESC;

-- New IPs for old accounts (real action names: OTP_VERIFIED for client/master login,
-- OAUTH_LOGIN for Google/Apple, STAFF_LOGIN for admin/support)
SELECT actor_id, metadata->>'ip' AS ip, min(created_at) AS first_seen
FROM audit_events
WHERE created_at > now() - interval '7 days'
  AND action IN ('OTP_VERIFIED', 'OAUTH_LOGIN', 'STAFF_LOGIN')
GROUP BY actor_id, metadata->>'ip'
HAVING min(created_at) > now() - interval '24 hours';

-- Mass-export attempts (real action names — see com/qleex/audit/ + DataExportService)
SELECT *
FROM audit_events
WHERE action IN ('DATA_EXPORT_COMPLETED', 'EXPORT_AUDIT_LOG', 'EARNINGS_EXPORT')
  AND created_at > now() - interval '24 hours'
ORDER BY created_at DESC;
```

## Notify (regulatory + users)

### Within 24 hours — Роскомнадзор

Submit at https://pd.rkn.gov.ru/operators-registry/notification-incident/

Required fields (template at [`docs/legal/rkn-breach-notification.md`](../legal/rkn-breach-notification.md)):
- Operator name + ИНН + registration number in Реестр операторов ПДн
- Incident date/time (UTC + Moscow)
- Categories of data affected (фио, телефон, email, биометрия — фото аватара = biometric)
- Number of subjects affected (estimated range)
- Cause of incident (technical / human / external attack)
- Immediate measures taken
- Planned remediation
- Contact person (DPO)

### Within 72 hours — affected users

Email or in-app notification to affected users containing:
- Date/time of incident
- Plain-language description of what was accessed
- What we recommend (reset password if applicable, watch for phishing)
- Apology and what we're changing
- Contact for questions (privacy@qleex.com)

Template: [`docs/legal/user-breach-email.md`](../legal/user-breach-email.md).

### Public statement

Coordinate with PR/leadership before posting. Status page incident with link to FAQ.

## Fix

Depends on root cause:
- **Credential leak** → rotate every secret in scope; force re-login; audit access logs from start of leak window.
- **Code vulnerability** → hotfix + security review of similar surfaces.
- **Misconfiguration** → fix in Terraform + add CI test that asserts the configuration (`tofu plan` diff should fail in CI if reverted).
- **Insider** → HR + legal handle; access revoked immediately.
- **Phishing** → user education + 2FA enforcement on admin accounts.

## Verify

1. Containment held (suspect actor cannot continue).
2. Audit chain integrity restored / documented.
3. РКН notification submitted within 24h with confirmation receipt.
4. User notification sent within 72h to all affected users.
5. Public status update posted.
6. Postmortem started (don't close — open and update for ≥30 days as findings come in).

## Postmortem

Mandatory. Plus:
- 30-day follow-up: any further reports? Did notification reach all users (bounce rate)?
- 90-day follow-up: were action items completed? CI test added? secret rotation cadence updated?
- File externally to legal counsel (privileged copy) for regulatory record.

## References

- 152-ФЗ ст. 19 (security of personal data processing)
- ст. 21 (notification obligations on breach) — 24h to РКН, 72h to subjects
- GDPR Art. 33-34 (parallel structure if EU subjects involved)
- Internal: [`docs/secrets-rotation.md`](../secrets-rotation.md), [`docs/legal/dpa-template.md`](../legal/dpa-template.md), [`docs/runbooks/disaster-recovery.md`](disaster-recovery.md)
