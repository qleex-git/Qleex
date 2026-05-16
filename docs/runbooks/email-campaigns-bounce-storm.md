# Email Campaigns — Bounce / Complaint Storm Runbook

**Owner:** backend (notifications/campaigns module) + ops + marketing
**Trigger:** `EMAIL_CAMPAIGN_AUTO_PAUSED` audit event fired, OR sustained
spike on `notification.email.campaign.bounce` /
`notification.email.campaign.complaint` counters.

---

## Why this matters

**Yandex Postbox enforces stricter complaint thresholds than Gmail** — a
campaign that ships ≥ 0.3% complaints can put the entire sender domain
into reputation purgatory. Recovery takes 24–72h of zero bulk sends plus
manual support intervention. The auto-pause logic in
`EmailCampaignAutoPauseService` exists specifically to keep us **under**
the Postbox threshold:

| Threshold (default) | Source | Property |
|---|---|---|
| `bouncePauseThresholdPercent`     | 2.0 % | `app.email.campaigns.bounce-pause-threshold-percent` |
| `complaintPauseThresholdPercent`  | 0.1 % | `app.email.campaigns.complaint-pause-threshold-percent` |
| `pauseThresholdMinSends`          | 100   | `app.email.campaigns.pause-threshold-min-sends` |

`pauseThresholdMinSends` prevents trip on the first few bounces — a
1/10 bounce ratio shouldn't pause a 10-send sample. Once `deliveredCount
≥ 100`, the percentage check kicks in.

## Auto-pause flow (what happened)

1. Postbox sends a `Bounce` or `Complaint` webhook event.
2. `PostboxWebhookEventDispatcher.applyBounceLike` finds the
   `notification_deliveries` row by `provider_message_id`, marks it
   FAILED, records `email_suppression`.
3. Because the delivery row has `campaign_id` set,
   `EmailCampaignAutoPauseService.onBounce` (or `onComplaint`) fires in
   a REQUIRES_NEW TX:
   - Atomic `+1` on `email_campaigns.bounce_count` (or
     `complaint_count`).
   - The matching `email_campaign_sends` row flips to FAILED.
   - Threshold check: if `(count / delivered) * 100 ≥ threshold` AND
     `delivered ≥ pauseThresholdMinSends`, the campaign transitions
     RUNNING/SCHEDULED → PAUSED.
   - `EMAIL_CAMPAIGN_AUTO_PAUSED` audit event with reason + counts +
     percent + threshold in metadata.

## Operator response — first 5 minutes

1. **Acknowledge the alert** in Grafana / Slack so other on-call know
   you're investigating.
2. **Pull the campaign state**:
   ```sql
   SELECT id, status, audience_size, delivered_count,
          bounce_count, complaint_count,
          (bounce_count::float / NULLIF(delivered_count,0) * 100) AS bounce_pct,
          (complaint_count::float / NULLIF(delivered_count,0) * 100) AS complaint_pct
     FROM email_campaigns
    WHERE id = '<uuid>';
   ```
3. **Pull the most recent failed sends to inspect bounce-type
   distribution**:
   ```sql
   SELECT failed_at, recipient, failure_class, error_message
     FROM notification_deliveries
    WHERE campaign_id = '<uuid>' AND status = 'FAILED'
    ORDER BY failed_at DESC LIMIT 50;
   ```
4. **Classify the root cause**:
   - Bulk **hard bounces** (`failure_class = PERMANENT`, error mentions
     "user unknown" / "mailbox does not exist") → audience filter pulled
     in stale or fake addresses.
   - Bulk **complaints** (`error_message` references "complaint" or
     `notification_deliveries.failure_class = PERMANENT` with bounce
     subtype "complaint") → content is being marked as spam. Either the
     subject/body trips spam filters OR the audience didn't actually
     opt-in.
   - **Mixed** → both above + likely also poor From-domain reputation.

## When to resume

**DO NOT** simply `/resume` and hope it works. The remaining audience
contains the same stale addresses; resuming will rapidly re-trip the
threshold and bake-in the bad reputation.

Resume only if:
- You've identified the bounce/complaint source AND can prove it's
  fixed (e.g. the campaign was sent to a deleted-users list — re-export
  the audience without the deleted segment, or rebuild the audience-
  filter to exclude the offending segment).
- The remaining PENDING send rows have been pruned of the bad
  recipients. Use:
  ```sql
  -- Cancel-out PENDING sends to addresses now in the suppression list
  UPDATE email_campaign_sends s
     SET status = 'SUPPRESSED', last_error = 'pre-resume_purge', failed_at = now()
   WHERE campaign_id = '<uuid>' AND status = 'PENDING'
     AND EXISTS (
         SELECT 1
           FROM user_auth_identities uai
           JOIN email_suppression es ON LOWER(uai.provider_user_id) = es.email
          WHERE uai.user_id = s.user_id AND uai.provider = 'EMAIL'
     );
  ```
- AND you've raised the threshold for THIS campaign (in
  `application.yml`) if the original threshold was too tight for the
  audience shape.

## When to cancel

- Bounce rate ≥ 5 % AND no clear remediation path → **cancel**.
  Postbox reputation is more valuable than the half-finished campaign.
- Complaint rate ≥ 0.3 % (Yandex SLA) → **cancel**. Even after fixing
  content, resuming will re-trip the gate.

## Postbox-side reputation check

If the cancelled campaign already shipped ≥ 1000 emails before pause:

1. Open Yandex Cloud → Postbox → Sending statistics for the
   `qleex.com` identity.
2. Check the per-domain reputation graphs (Gmail, Yandex Mail, Mail.ru,
   Outlook). A 4–6 hour dip is recoverable; a sustained 24h+ red zone
   needs a support ticket.
3. **Halt all bulk sends** (set `app.email.campaigns.enabled=false`)
   for ≥ 24h while reputation recovers. Transactional sends (booking
   confirmations, OTPs) continue normally — they use a separate
   `transactional-tracked` / `transactional-untracked` configuration
   set and are NOT throttled by Postbox alongside the campaign domain.

## Threshold tuning

The defaults (2 % bounce / 0.1 % complaint) are deliberately
conservative. If a specific campaign type consistently runs cleaner
(e.g. a curated audience with ≤ 0.5 % bounces), tightening the
threshold for THAT campaign requires:

1. Restart with new `EMAIL_CAMPAIGNS_BOUNCE_PAUSE_PCT` /
   `EMAIL_CAMPAIGNS_COMPLAINT_PAUSE_PCT` env vars.
2. Document the new threshold + rationale in the campaign's audit
   metadata (manual note via admin UI).
3. Revert defaults after the campaign completes.

## Metrics to watch

- `notification.email.campaign.bounce {result=recorded}` — per-bounce
  rate.
- `notification.email.campaign.complaint {result=recorded}` — per-
  complaint rate.
- `notification.email.campaign.auto_pause {reason=bounce|complaint}` —
  fires once per pause.
- `notification.email.campaign.pending_queue_depth` — total PENDING
  rows across all campaigns. Sudden flat line + pause = expected;
  sustained climb = worker stalled (different runbook).
- `notification.email.suppression.added {reason=HARD_BOUNCE|COMPLAINT}`
  — domain-wide hard-bounce / complaint rate (cross-campaign).

## Related

- `email-campaigns-pause-resume.md` — manual ops controls.
- `email-campaigns-snapshot.md` — audience-snapshot semantics.
- `email-deliverability.md` — Postbox identity + reputation playbook.
