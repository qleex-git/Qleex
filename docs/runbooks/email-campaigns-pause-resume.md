# Email Campaigns — Pause / Resume / Cancel Runbook

**Owner:** backend (notifications/campaigns module) + ops
**Surface:** `POST /api/v1/admin/email-campaigns/{id}/{pause|resume|cancel}`
**Master flag:** `app.email.campaigns.enabled` (env `EMAIL_CAMPAIGNS_ENABLED`, default OFF)

---

## When to use this runbook

- Operator needs to halt an in-flight campaign mid-send (typo in subject,
  wrong audience, last-minute legal review).
- Auto-pause fired (`EMAIL_CAMPAIGN_AUTO_PAUSED` audit event) and the
  operator has investigated + cleared the underlying issue.
- Campaign needs to be cancelled outright (no resume planned).

## Status transition cheat sheet

| Action | Allowed-from states | Target state | Reversible? |
|---|---|---|---|
| `/pause`  | `SCHEDULED`, `RUNNING`               | `PAUSED`    | yes via `/resume` |
| `/resume` | `PAUSED`                             | `SCHEDULED` | re-enters scheduler-pickup |
| `/cancel` | `DRAFT`, `SCHEDULED`, `RUNNING`, `PAUSED` | `CANCELLED` | **NO** — terminal |

Terminal states (`COMPLETED`, `CANCELLED`, `FAILED`) accept none of the
above and return `409 EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION`.

## UI steps

1. Open Admin → Email campaigns → click campaign row.
2. Status pill shows current state. Use the **Pause / Resume / Cancel**
   button.
3. Action emits an audit row (`EMAIL_CAMPAIGN_PAUSED` /
   `_RESUMED` / `_CANCELLED`). The button is disabled if the transition
   is not allowed from the current state.

## Direct API (cURL fallback)

```bash
TOKEN=<admin JWT>
ID=<campaign UUID>
curl -X POST "https://qleex.com/api/v1/admin/email-campaigns/$ID/pause" \
     -H "Authorization: Bearer $TOKEN"
```

## SQL — last-resort emergency stop

If the admin endpoint is down:

```sql
-- Inspect first
SELECT id, status, scheduled_at, started_at,
       audience_size, delivered_count, bounce_count, complaint_count
  FROM email_campaigns
 WHERE id = '<campaign-uuid>';

-- Hard pause (manual)
UPDATE email_campaigns
   SET status = 'PAUSED', updated_at = now()
 WHERE id = '<campaign-uuid>' AND status IN ('SCHEDULED', 'RUNNING');

-- Hard cancel (manual). Pending send rows are kept for audit; the worker
-- treats CANCELLED as a hard-stop and will not pick them up.
UPDATE email_campaigns
   SET status = 'CANCELLED', updated_at = now()
 WHERE id = '<campaign-uuid>' AND status IN ('DRAFT', 'SCHEDULED', 'RUNNING', 'PAUSED');
```

**Important:** SQL-direct updates DO NOT emit audit events. Follow up
with a manual audit log entry via the admin UI's "Note" feature so the
V25 audit chain reflects the operator action.

## What happens to PENDING sends?

| Transition | PENDING send-row behaviour |
|---|---|
| → `PAUSED` | Stays PENDING. In-flight provider calls (already sent to Postbox) complete normally. Next scheduler tick sees PAUSED → does not pick up. |
| → `CANCELLED` | Stays PENDING. Worker treats CANCELLED as hard-stop and never picks up. Rows kept for audit forensics. |
| → `RUNNING` after `/resume` | Worker re-enters pickup on the next 30s scheduler tick. |

Per-recipient at-most-once is preserved through the
`UNIQUE(campaign_id, user_id)` constraint on `email_campaign_sends` plus
the worker's idempotent "no-op on non-PENDING row" check.

## Operator checklist after pause

1. **Read the audit row** to understand why (manual vs auto-pause).
   ```sql
   SELECT created_at, action, metadata
     FROM audit_events
    WHERE entity_type = 'EMAIL_CAMPAIGN' AND entity_id = '<campaign-uuid>'
    ORDER BY created_at DESC LIMIT 10;
   ```
2. **Check the bounce/complaint counters** in `email_campaigns` and
   compare against the campaign's content. A 5%+ bounce rate usually
   means the audience filter pulled in stale addresses — see
   `email-campaigns-bounce-storm.md`.
3. **Decide**: resume (if root cause cleared), cancel (if content needs
   revising), or leave PAUSED for further investigation.

## Related

- `email-campaigns-bounce-storm.md` — what to do when auto-pause fires.
- `email-campaigns-snapshot.md` — audience-snapshot semantics during
  pause / resume.
- `email-deliverability.md` — Postbox reputation + suppression-list ops.
