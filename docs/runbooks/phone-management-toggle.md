# Phone-Management Flag — Enable Runbook

**Owner:** backend (`auth/sender` module) + ops
**Default state:** OFF (master `application.yml` default — `PHONE_MANAGEMENT_ENABLED=false`)
**Effective state:** OFF in every profile until the flip below.
**Removal trigger:** ≥30 days green SLOs in prod with the flag ON. The flag stays as an emergency kill-switch.

---

## Purpose

`app.phone.management.enabled` (env `PHONE_MANAGEMENT_ENABLED`) gates the entire
phone-management surface:

- Authenticated: `POST /api/v1/app/me/phone/add`, `/verify-add`,
  `/change-request`, `/change-confirm`
- Public: `GET /api/v1/public/phone/revert?t=...` + matching `POST`

`PhoneManagementController` registers via `@ConditionalOnProperty` against
this flag; when OFF the controller bean is absent and every endpoint returns
**404 Not Found**.

**This flag is INDEPENDENT of `app.auth.phone.enabled`** (the login-OTP flag).
A deployment can run phone-management while phone-OTP-login is off — useful
for an email-first cohort attaching a phone for marketing-only notifications.
See `PhoneManagementProperties.kt` KDoc.

When ON, a user with a verified email identity can:
- Attach a new phone via `/me/phone/add` + `/verify-add` (step-up required)
- Swap an existing verified phone via `/me/phone/change-request` +
  `/me/phone/change-confirm` (step-up required, 48h cooldown)
- Click the revert link in the alert SMS to the OLD number within 24h to
  roll back the change

---

## Pre-flip checklist (BLOCKING)

1. **V69 + V70 migrations applied in prod.** Confirm via
   `SELECT max(version) FROM flyway_schema_history WHERE success=true;` — must
   be ≥70.
2. **`app.unsubscribe.secret` non-blank in prod.** `PhoneManagementService.init`
   throws `IllegalStateException` on startup if the flag is ON and the secret
   is blank — boot fails before health is reachable. Same secret as
   email-management; if email-management is already ON in prod, this is satisfied.
   Otherwise: verify the Lockbox key `UNSUBSCRIBE_HMAC_SECRET` is set.
3. **`SmsSender` bean wired.** `PhoneManagementService.init` logs a WARN (not
   throw) if the bean is missing while the flag is ON, but every OTP + alert
   SMS will fail at send time. Confirm via boot log:
   ```
   grep -E "SmsSender.*configured|SmsSenderStartupValidator" prod/app.log
   ```
   `SmsSenderStartupValidator` fails-fast on prod/staging if `SmsSender` is
   missing when `app.auth.phone.enabled=true`. If phone-auth-login is OFF
   but phone-management ON, the validator is silent — manual confirmation
   required.
4. **SuspiciousActivitySignals bean reachable.** Boot log should NOT contain
   `SuspiciousActivitySignals bean is NOT wired`. Redis is the underlying
   dependency — confirm with `redis-cli -h $REDIS_HOST PING`.
5. **SMS aggregator capacity headroom.** Phone management adds an estimated
   2 SMS per change-event:
   - 1 OTP to NEW number
   - 1 alert SMS to OLD number with revert link
   Plus 1 confirmation SMS to OLD number on revert-click.
   Assume worst-case 1% of MAU changes phone per month. Verify SMS-credit
   reserve covers MAU × 0.01 × 3.
6. **Grafana dashboards alert wiring:**
   - `phone.management.action{action,result}` — 4 series × 6 actions = 24 series.
     Add alert on `result=error` rate > 0 over 5 min.
   - `phone.management.staff_blocked` — alert on rate > 0 (staff probe
     indicates either an audit-bypass attempt or a real legacy
     staff-with-phone account that needs investigation).
   - `phone.suspicious_pattern{pattern=phone_change_after_password|phone_change_after_device_change}`
     — burst alert; threshold tuned per environment.
   - `phone.management.revert.identity_drift` — should NEVER fire in prod
     (impossible while cooldown 48h > revert window 24h). Any non-zero value
     = config drift or admin tool bypass; page on-call.
   - `phone.management.pending_change.finalized` — daily reaper signal.
     If flat for >36h, scheduler is stuck (cron / shedlock issue).

---

## The flip

```bash
# Edit Lockbox secret + env var, then rolling-restart.
yc lockbox payload add --name qleex-prod-app-env --key PHONE_MANAGEMENT_ENABLED --text-value true
# Restart the app VMs one by one to pick up the new env var.
ssh prod-vm-1 'sudo systemctl restart qleex-app && sleep 30 && systemctl status qleex-app'
# Wait for /actuator/health green before moving to vm-2 (etc.)
```

Frontend mirror: `NEXT_PUBLIC_PHONE_MANAGEMENT_ENABLED=true` MUST be flipped
on the next qleex-web deploy (same Lockbox / Vercel env). Without it the
`/profile/security` UI keeps the buttons hidden even though the backend is
serving the endpoints — no functional break, just a missing UI surface.

---

## Post-flip verification

1. **Smoke test from a real user account:**
   ```
   # 1. Step up (re-enter recent OTP) on /profile/security.
   # 2. Click "Сменить телефон", enter a NEW number you control.
   # 3. Verify OTP SMS arrives on NEW SIM within 30s.
   # 4. Enter OTP — verify "Номер изменён" toast + alert SMS arrives on OLD SIM.
   # 5. Click the revert link in the OLD-SIM SMS — verify the HTML confirm page.
   # 6. Click "Отменить смену" — verify identity rolls back + confirmation SMS.
   ```
2. **Audit chain integrity:**
   ```sql
   SELECT action, count(*) FROM audit_events
    WHERE created_at > now() - interval '1 hour'
      AND action LIKE 'PHONE_%'
    GROUP BY action;
   ```
   Expect rows for `PHONE_CHANGE_REQUESTED`, `PHONE_CHANGED`,
   `PHONE_CHANGE_REVERTED` after smoke test.
3. **Metrics:**
   - `phone.management.action{action,result}` series populating.
   - `phone.management.pending_change.finalized` will tick after 24h+ when
     the cron-scheduled reaper first runs.

---

## Rollback

Setting `PHONE_MANAGEMENT_ENABLED=false` + rolling restart is sufficient. The
controller bean disappears; existing `pending_phone_changes` rows remain in
the DB and:
- The reaper (`PendingPhoneChangeCleanupScheduler`) keeps running regardless
  of the flag — per `feedback_no_gate_retention`, retention schedulers MUST
  outlive their producer flag, otherwise rows from the previous ON window
  zombie indefinitely.
- Active revert tokens become unusable (the public `/p/revert` endpoint
  returns 404). Users who clicked the link mid-rollback see "Ссылка
  недействительна". Acceptable trade-off for an emergency kill-switch.
- DataExport and AccountDeletion paths continue to honour the rows
  (export includes them; deletion purges them) — these are unconditional.

If the rollback is in response to a security incident (suspicious-pattern
alert burst), additionally:
1. Snapshot `pending_phone_changes` for forensics:
   ```sql
   COPY (SELECT * FROM pending_phone_changes WHERE created_at > '<incident_start>')
     TO STDOUT WITH CSV HEADER;
   ```
2. Cross-reference audit_events for the same user-ids.

---

## Known caveats

- **Revert window: 24h, anchored to alert-SMS-sent time** (not change-confirm).
  Defeats the delay-attack where an attacker stalls confirm to extend the
  victim's window.
- **Cooldown: 48h between change ATTEMPTS** (not completions). An abandoned
  change request still consumes cooldown — by design (rate-limits attempts,
  not just completions).
- **SERIALIZABLE-conflict on confirm surfaces as `EMAIL_CHANGE_CONFLICT`** in
  the error envelope. Shared envelope across email + phone — same retry
  semantics on the FE. Not a bug.
- **OTP delivered via SmsSender, NOT PhoneCodeDeliveryService.** Phone-management
  deliberately uses SmsSender directly so the OTP MUST hit the NEW SIM (proving
  possession). Going through PhoneCodeDeliveryService would route via TG-Gateway
  for users with a linked Telegram, defeating the SIM-possession check.
- **Frontend visibility guard** (`isPhoneManagementEnabled` AND
  (`user.phone || isPhoneAuthEnabled`)) means: a user with no phone identity
  on a deployment with `PHONE_AUTH_ENABLED=false` won't see "Добавить
  телефон" even if management is ON. Intentional — no honest path to attach
  a phone when auth is off (the management add-flow uses standard SMS-OTP).
