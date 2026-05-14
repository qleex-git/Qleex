# Lost-both-emails Recovery Runbook

**Owner:** Customer Support (CS) + Backend (escalation)
**Trigger:** A user contacts support saying they cannot access either the OLD email (the address bound to the account) OR the NEW email (the address they tried to change to in a recently-confirmed change-flow).
**Frequency:** Rare (low single-digit per month at scale).
**Reference:** `docs/plans/email-system.md` §13.10, §14.5.

---

## Why this runbook exists

The email-management flow (`docs/plans/email-system.md` §1) is deliberately
self-service and HMAC-token-driven so an account compromise on one inbox
cannot take over the other. That same property breaks the recovery path
when the user legitimately loses access to BOTH inboxes:

- The 24h revert link sits in the OLD inbox — useless if the user can't
  read it.
- The change-confirm OTP went to the NEW inbox — useless if the user
  can't read that either.
- `EmailManagementService` will not let the user re-initiate a change
  inside the 48h cooldown (`app.email.management.change-cooldown-hours`)
  even with valid step-up auth.

This runbook is the controlled override path. It writes a `revoked_at`
audit row (separate from user-clicked `reverted_at` per V49 schema design)
so post-incident analysis can distinguish support intervention from user
self-service.

---

## Pre-checks (BLOCKING — do every time, no exceptions)

A confidently-acting attacker walks support through the same story. The
gating is the user-identity proof, not the inbox-loss story.

1. **Strong identity proof.** Ticket must include AT LEAST TWO of:
   - government-ID photo with selfie (matches `users.name` + age),
   - an existing booking from this user with a known master who confirms
     attendance,
   - a phone-OTP exchange on the phone bound to the account
     (`users.phone` is `*verified*` on the identity row),
   - a Telegram link verification via `@QleexBot` `/whoami` returning
     a chat ID matching `users.telegram_client_chat_id`.

2. **Verify the change actually happened recently** — pull the audit:
   ```sql
   SELECT created_at, action, entity_id
     FROM audit_events
    WHERE actor_id = '<user-uuid>'
      AND action IN ('EMAIL_CHANGED', 'EMAIL_CHANGE_REVERTED', 'EMAIL_CHANGE_REVOKED')
    ORDER BY created_at DESC
    LIMIT 10;
   ```
   If the latest `EMAIL_CHANGED` is > 14 days old this runbook is the
   wrong tool — route to the standard "I lost my email" flow which adds
   a fresh email via `/me/email/add` after re-auth on phone or Telegram.

3. **Confirm pending row exists** — there must be a non-terminal row for
   support to act on:
   ```sql
   SELECT id, old_email, new_email, old_email_alert_sent_at, revert_expires_at,
          finalized_at, reverted_at, revoked_at
     FROM pending_email_changes
    WHERE user_id = '<user-uuid>'
    ORDER BY created_at DESC
    LIMIT 5;
   ```
   - If `reverted_at IS NOT NULL` → user already reverted; the email on
     the account is the OLD one. Route to standard "lost email" flow.
   - If `finalized_at IS NOT NULL` → the 24h window expired; the row is
     historic. The change is permanent under the documented contract.
     Escalate to backend lead — overriding this requires a manual SQL
     `UPDATE` outside the scope of this runbook.
   - If all three are NULL → eligible for revocation (proceed).

---

## Recovery action — manual revocation

**Authorised executors:** backend on-call only. CS escalates with the
filled-in pre-check checklist; backend executes the SQL inside a
transaction with explicit ROLLBACK if the row count comes back wrong.

```sql
BEGIN;

-- 1. Mark the pending row as revoked (NOT reverted — separate column for
--    forensic separation). Do this FIRST so the UPDATE-RETURNING below
--    cannot race with a user-clicked revert.
UPDATE pending_email_changes
   SET revoked_at = now()
 WHERE id = '<pending-uuid>'
   AND finalized_at IS NULL
   AND reverted_at IS NULL
   AND revoked_at IS NULL
RETURNING id, old_email, new_email;
-- Verify exactly one row returned. Zero rows = race or wrong id; ROLLBACK.

-- 2. Roll the identity back to the OLD email. Same row, no delete-create.
UPDATE user_auth_identities
   SET provider_user_id = '<old-email-from-row-1>'
 WHERE user_id = '<user-uuid>'
   AND provider = 'EMAIL'
   AND verified = true
RETURNING id, provider_user_id;
-- Verify exactly one row returned and provider_user_id matches the OLD email.

-- 3. Append audit (the schedulers and dashboards key off action=EMAIL_CHANGE_REVOKED).
--    actor_id is the SUPPORT staff user, NOT the affected user — distinguishes
--    self-service from intervention in queries.
INSERT INTO audit_events (id, actor_id, action, entity_type, entity_id, created_at)
VALUES (
  gen_random_uuid(),
  '<support-staff-uuid>',
  'EMAIL_CHANGE_REVOKED',
  'EMAIL',
  -- maskEmail format from EmailManagementService — first char + *** + domain
  '<masked-old-email> ← <masked-new-email>',
  now()
);

COMMIT;
```

---

## Post-action

1. **Out-of-band notify the user via the verified phone or Telegram chat**
   that the change has been rolled back. Do NOT email — the address may
   still be compromised.
2. **Invalidate the booking-guard cache** so the next booking sees the
   restored state without 60s lag:
   ```bash
   ssh deploy@qleex.com 'curl -sS -X POST localhost:8080/actuator/caches/email_guard_cache?clear=true \
       -H "X-Internal-Auth: $(cat /etc/qleex/internal-auth-token)"'
   ```
   (This endpoint is internal-only — see `EmailVerificationGuard.invalidate`;
   if it's not yet exposed, restart the backend instead — startup empties
   the in-process Caffeine cache.)
3. **Force a sign-out for that user** from active sessions:
   ```sql
   DELETE FROM refresh_tokens WHERE user_id = '<user-uuid>';
   ```
   The user will need to re-auth on next access — phone OTP works since
   `users.phone` is unaffected. Forces any session held by the attacker
   on the NEW inbox to terminate.
4. **Log the incident** in the support ticket with: pending row ID,
   pre-check evidence (which TWO+ identity proofs were used), the
   support staff actor ID, and the timestamp. Used by quarterly audit
   to detect runbook abuse.

---

## What this runbook does NOT do

- **Does NOT** add a new email. The user must re-add via `/me/email/add`
  after they re-authenticate; this runbook only restores the OLD address.
- **Does NOT** bypass the 48h cooldown for FUTURE changes. The next
  `change-request` after a manual revoke still observes the cooldown
  unless support also manually clears it (separate SQL, separate audit).
- **Does NOT** apply if both addresses are bouncing/suppressed. In that
  case the underlying problem is suppression, not key loss — route to
  `bounce-rate-spike.md` (when written) or have the user add a fresh
  third email via the standard add-flow.
