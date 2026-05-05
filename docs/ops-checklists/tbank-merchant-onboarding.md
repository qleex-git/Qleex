# T-Bank Acquiring merchant onboarding

**I-block**: I27-1
**Effort**: days (T-Bank-side review takes 1-3 business days)
**Pre-requisites**: registered legal entity (ООО / ИП), valid OGRN/ИНН, settlement account at any RF bank, completed legal review of agency-of-record vs commission model (I38-1 — affects fiscalization), `qleex.com` domain owned and pointed at our prod IP
**Cost**: per-transaction commission (~1.5-2.5% depending on volume tier); no setup fee

## Pre-flight

- [ ] Legal entity documents: charter (устав), OGRN certificate, ИНН certificate, statement from EGRUL (no older than 30 days)
- [ ] Director's passport scan, signature card
- [ ] Settlement account details (расчётный счёт, БИК, name of correspondent bank)
- [ ] Decided fiscalization mode (`docs/fiscalization.md`):
  - **Agent-of-record** — Qleex pays the master via commission settlements, T-Bank fiscalizes for the master under master's tax mode. Requires master self-employed certification.
  - **Commission** — Qleex acts as commissionaire under ст. 990 ГК РФ; T-Bank fiscalizes for Qleex (we receive 100% then pay master out separately).
- [ ] Approved Privacy Policy + Public Offer published at `qleex.com/legal/privacy` and `qleex.com/legal/public-offer` (T-Bank reviewer reads these).
- [ ] Production HTTPS endpoint reachable at `https://api.qleex.com/api/v1/webhooks/tbank` (HTTP 200 on GET? — most acquirers do reachability test)

## Walkthrough

1. Open https://www.tbank.ru/business/internet-acquiring/ → "Подключить".
2. Sign in or register a `b2b.tbank.ru` account. Tie it to your director's mobile phone (3FA with SMS code on every login).
3. Fill the "Заявка на интернет-эквайринг" form:
   - Тип бизнеса: услуги, ОКВЭД 96.02 (парикмахерские/косметические) or 96.04 (физкультурно-оздоровительная) etc.
   - Сайт: `https://qleex.com`
   - Описание услуги: "Платформа онлайн-записи к мастерам индустрии красоты с предварительной оплатой бронирования"
   - Средний чек: <ваша оценка ₽>
   - Прогноз оборота в месяц: <оценка>
4. Upload pre-flight documents.
5. Submit. T-Bank reviewer responds within 1-3 business days via email or in-cabinet message.
6. **On approval**: terminal credentials appear in the cabinet under "Терминалы → <ID> → Настройки".
7. **Configure** the terminal:
   - **Notification URL** (callback): `https://api.qleex.com/api/v1/webhooks/tbank`
   - **Success URL** (browser redirect after pay): `https://qleex.com/bookings/payment-return?status=success`
   - **Fail URL**: `https://qleex.com/bookings/payment-return?status=fail`
   - **Receipt mode**: "включена фискализация" — required by 54-ФЗ.
   - **OFD ИНН**: T-Bank's OFD (Платформа ОФД typically) — usually pre-filled by T-Bank.
8. **Capture mode** — set to "Двухстадийная" (TWO_STAGE) to match our `PaymentService` `capturePayment` / `voidPayment` flow.
9. Get the IP allowlist for callbacks (T-Bank publishes this; current IPs at https://www.tbank.ru/business/internet-acquiring/develop-it/, change rarely).
10. **Test mode first**: T-Bank gives a separate test terminal with `TerminalKey: TEST*` for sandbox. Run smoke pay with card `4300 0000 0000 0777`.

## Map results to env vars

| T-Bank cabinet field | `.env.prod` / Lockbox key |
|---|---|
| TerminalKey | `TBANK_TERMINAL_KEY` |
| Password | `TBANK_PASSWORD` |
| Notification URL | already set in `application.yml` via `TBANK_NOTIFICATION_URL` env (set to the URL above) |
| Allowlisted IPs | `TBANK_WEBHOOK_ALLOWED_IPS` (comma-separated CIDRs) |
| Return URL (success) | `TBANK_RETURN_URL` (success template; fail derived) |

## Verification

There is no dedicated "test-init" admin endpoint — verify end-to-end with a
real test booking and inspect the resulting rows directly.

```bash
# 1. Live test booking from a master account, paid with test card
#    4300000000000777. Watch the payments table directly:
psql "$DATABASE_URL" -c "
  SELECT id, external_id, status, amount_kopecks, provider_raw_status,
         created_at, updated_at
  FROM payments
  ORDER BY created_at DESC LIMIT 3;"
# Expected: status transitions CREATING → PENDING → AUTHORIZED → CONFIRMED.

# 2. Webhook arrival check — backend must log the inbound notification.
docker compose logs -f backend | grep "webhooks/tbank"
# Expected: "Received TBANK webhook for OrderId=<...>" within 10s of payment.

# 3. Cross-check webhook_events for retries / errors.
psql "$DATABASE_URL" -c "
  SELECT id, source, event_type, attempts, error, received_at, processed_at
  FROM webhook_events
  WHERE received_at > now() - interval '15 minutes'
  ORDER BY received_at DESC;"

# 4. Optional: audit_events confirms the auth flow (real action constants
#    are OTP_VERIFIED / OAUTH_LOGIN / STAFF_LOGIN — booking creation is
#    NOT in audit_events; it lands in outbox_events as a BOOKING_CREATED
#    DomainEventType for downstream notifications).
psql "$DATABASE_URL" -c "
  SELECT action, entity_type, created_at
  FROM audit_events
  WHERE created_at > now() - interval '15 minutes'
  ORDER BY created_at DESC;"
```

## Common pitfalls

- **OFD rejection**: if `Receipt.Email` is empty AND we send fiscalization, T-Bank rejects with "Email обязателен". The frontend already collects email at booking-creation; ensure backend's `PaymentReceiptBuilder` populates it.
- **Notification URL not reachable**: the reviewer probes the URL during onboarding. If your prod is firewalled (security-group misconfig), onboarding stalls. Fix the SG (port 443 from any) and reply to the reviewer.
- **Allowlist IPs change**: subscribe to the T-Bank developer mailing list. Mitigation in code: `WebhookController` returns 403 on IP mismatch but also increments `payments_webhook_ip_mismatch_total` metric — Alertmanager will page if this stays >0 for >1h.
- **Test mode never live-promoted**: T-Bank requires a separate "production application" — they explicitly mark live terminals "Production" in the cabinet. Don't ship `TBANK_TERMINAL_KEY=TEST*` to prod.
- **54-ФЗ taxation enum**: `usn_income` for ИП/ООО on USN; `patent` for ИП on patent; mismatch → fiscalization fails per-receipt. Configure per master if you support multiple modes (currently single mode in `app.payments.fiscal.taxation`).

## Rotation

Every 90 days OR after suspected compromise. Process documented in
[`docs/secrets-rotation.md`](../secrets-rotation.md) under "TBANK_PASSWORD".

## See also

- [`docs/fiscalization.md`](../fiscalization.md)
- [`docs/runbooks/payments-failing.md`](../runbooks/payments-failing.md)
- T-Bank API spec: https://www.tbank.ru/kassa/develop/api/
