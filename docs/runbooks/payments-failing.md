# Payments failing

**Severity default**: SEV1 (booking flow blocked) → SEV2 (refunds-only or webhook-only)
**Owner**: ops on-call

## Symptoms

- Alertmanager: `PaymentSuccessLow` (success rate <99% over 5m, traffic > 0)
- Sentry spike from `com.qleex.payments.*`
- Users report stuck "Оплата" page or "Не удалось оплатить"
- T-Bank dashboard: webhook delivery errors

## First 5 minutes (mitigation)

1. **Confirm scope**:
   ```sh
   # Grafana → Resilience dashboard → tbank circuit-breaker state
   # If state=OPEN → T-Bank-side outage; flip the kill-switch
   ```
2. **If T-Bank is the source** (CB OPEN, slow-call rate >50%, or T-Bank status page red): flip the feature flag.
   ```sh
   # Set in Lockbox `qleex-prod-app-env`:
   PAYMENTS_ENABLED=false
   # Trigger re-deploy or restart container — gating is @ConditionalOnProperty,
   # not runtime-toggleable yet (W9.3 remaining).
   docker compose -f docker-compose.prod.yml up -d --force-recreate backend
   ```
   Booking flow falls back to "оплата при посещении" path. Bookings continue, no money moves.
3. **Notify** in `#ops-critical`: "PAYMENTS_ENABLED=false at HH:MM, monitoring, ETR <X>".
4. **Status page** — post incident via `deploy/scripts/incident-post.sh`.

## Diagnose

| Hypothesis | Where to look |
|---|---|
| T-Bank API down | https://status.tbank.ru, Grafana → tbank CB state, Loki `{app="qleex-backend"} \|= "TBankPaymentClient"` |
| Webhook IP changed | Loki `{app="qleex-backend"} \|= "payments_webhook_ip_mismatch"`, T-Bank dashboard → Notification URL settings |
| OrderId mismatch | Loki `\|= "OrderId fallback"` (F2 backfill triggers when payload missing OrderId — `payments_webhook_recovered_by_order_id_total` counter increments) |
| Refund stuck | SQL: `SELECT * FROM refunds WHERE status='PENDING' AND created_at < now()-interval '30m'` |
| Outbox jammed | Grafana → outbox panel: `outbox_failed_total` rate, `outbox_processed_total` lag |
| Receipt rejected by ОФД | Loki `\|= "fiscalization"` and Sentry `tag:provider:tbank tag:level:error` |

Webhook-specific:
```sh
# Live tail webhook receipts
docker compose logs -f backend | grep "webhooks/tbank"

# Inspect webhook event log directly (raw payloads + retry history).
# Schema: id, source, external_id, event_type, payload, received_at,
# processed_at, error, attempts, next_retry_at. There is NO `status`
# column — readiness is `processed_at IS NULL` AND `next_retry_at <= now()`.
psql "$DATABASE_URL" -c "
  SELECT id, source, event_type, attempts, error, received_at, processed_at
  FROM webhook_events
  WHERE received_at > now() - interval '1 hour'
  ORDER BY received_at DESC LIMIT 20;"
```

Database probe for stuck payments:
```sql
-- 'CREATING' = saved locally but never confirmed by provider call
-- (CreatePaymentRetryScheduler cleans these up after 23h via app.payments.creating-expiry-hours)
SELECT id, external_id, status, amount_kopecks, created_at, updated_at,
       provider_raw_status, provider_last_error_code
FROM payments
WHERE status IN ('CREATING', 'PENDING', 'AUTHORIZED')
  AND created_at < now() - interval '15 minutes'
  AND (status != 'AUTHORIZED' OR hold_expires_at < now() + interval '1 hour')
ORDER BY created_at DESC
LIMIT 50;
```

## Fix

- **T-Bank-side outage**: nothing to fix in our code. Wait for T-Bank, keep flag off, post status updates every 30 min.
- **Webhook IP changed**: update `TBANK_WEBHOOK_ALLOWED_IPS` in Lockbox, redeploy.
- **Stuck payment** — inspect provider-side state through admin endpoint, then force-resolve:
  ```sh
  # 1. See where T-Bank actually stands on this payment
  curl -fsS -H "Authorization: Bearer $ADMIN_TOKEN" \
    https://api.qleex.com/api/v1/admin/payments/<paymentId>/provider-state

  # 2a. Provider says CONFIRMED but we still have AUTHORIZED locally → force-capture
  curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
    -H "Content-Type: application/json" \
    -d '{"reason": "<incident-id> provider-state confirmed CONFIRMED"}' \
    https://api.qleex.com/api/v1/admin/payments/<paymentId>/force-capture

  # 2b. Provider says CANCELED / REVERSED → force-cancel locally
  curl -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
    -H "Content-Type: application/json" \
    -d '{"reason": "<incident-id> provider-state confirmed CANCELED"}' \
    https://api.qleex.com/api/v1/admin/payments/<paymentId>/force-cancel

  # 3. Bulk inspection of stuck-AUTHORIZED inventory (>6h old by default)
  curl -fsS -H "Authorization: Bearer $ADMIN_TOKEN" \
    "https://api.qleex.com/api/v1/admin/payments/stuck?hours=6"
  ```
  Background reconciliation runs hourly via `ReconcileScheduler` (`app.payments.reconcile-interval`). `/actuator/scheduledtasks` lists registered jobs but is read-only — to pause a scheduler in an emergency either flip its feature flag, restart with `--app.payments.enabled=false`, or scale the backend to 0 replicas (single-VM: `docker compose stop backend`).
- **Refund stuck**: check `refunds_pending_stale` Prom alert. Refunds get retried automatically by `RefundReconcileScheduler` every 5 min; if it's stuck, restart backend or use a force-cancel on the underlying payment as escape hatch.

## Verify

1. Re-flip `PAYMENTS_ENABLED=true`, redeploy.
2. Live test from a master account: create + pay test booking with T-Bank test card `4300 0000 0000 0777`.
3. Grafana — payment success rate climbing back to ≥99% over 10 minutes of traffic.
4. No `payments_webhook_ip_mismatch`, no PENDING > 15 min, no `outbox_failed_total` accumulation.

## Postmortem

If outage > 15 min OR > 100 affected users → file via `postmortem-template.md`.
