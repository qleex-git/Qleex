# SMS.ru — fallback OTP delivery

**I-block**: I27-9
**Effort**: ~3-7 business days (юрлицо verification + SMS sender approval)
**Pre-requisites**: registered legal entity, ИНН, OGRN
**Cost**: pay-as-you-go ~3-4 ₽/SMS for RU mobile; volume discounts at 100k+/month

Used as a fallback path for OTP delivery when Telegram Gateway
delivery fails or user doesn't have Telegram.

## Pre-flight

- [ ] Decide sender ID ("имя отправителя"): default candidate `Qleex`.
      Russian regulators (Минцифры) require ID approval — alphanumeric
      IDs reviewed individually; rejected IDs come back as "not enough
      brand presence" if you don't already have a public site.
- [ ] Have public-offer + privacy policy live at `qleex.com/legal/*`
      before applying — reviewers click these.

## Walkthrough

1. Open https://sms.ru → "Регистрация".
2. Choose "Юридическое лицо" tab. Enter ИНН — sms.ru auto-pulls
   company name from EGRUL.
3. Director name + contact phone (verified via OTP).
4. After signup → cabinet → "Имена отправителей" → "Заявка на новое имя".
   - Имя: `Qleex`.
   - Тип услуги: "сервисные" (transactional, not marketing).
   - Поясние использования: "OTP-коды для авторизации пользователей
     платформы записи к мастерам красоты qleex.com".
   - Привязка к сайту: `https://qleex.com`.
5. Submit → 1-3 business days for sms.ru to forward to operators
   (Билайн / МТС / МегаФон / Tele2 each review independently).
6. After approval, get **API ID** from cabinet → Settings → API.

## Map results to env vars

| sms.ru cabinet | `.env.prod` / Lockbox |
|---|---|
| API ID | `SMS_RU_API_ID` |
| Sender ID | `SMS_RU_FROM=Qleex` |
| (toggle) | `SMS_RU_ENABLED=true` |

## Verification

```bash
# 1. Live test send (costs ~3 ₽)
curl "https://sms.ru/sms/send?api_id=$SMS_RU_API_ID&to=+79991234567&msg=Qleex+test+%D0%9F%D1%80%D0%BE%D0%B2%D0%B5%D1%80%D0%BA%D0%B0&json=1"
# Expected: {"status":"OK","status_code":100,...}

# 2. Backend send via real flow
# Trigger phone OTP from a real account → SMS arrives within 60s
# from sender "Qleex".
```

## Common pitfalls

- **Sender rejection** ("низкая узнаваемость"): operators sometimes
  reject the alphanumeric ID. Workaround: use generic numeric short
  code `2299` (sms.ru pre-approved) for the first month; re-apply
  for branded ID after public launch when traffic is visible.
- **MNP (number portability)**: a phone ported between operators may
  be temporarily unreachable. Backend's Resilience4j retry handles
  this; one missed OTP reattempts.
- **Quota exhaustion**: pre-paid balance drops to 0 → silent failures.
  Set up auto-recharge in cabinet. The canonical metric for SMS-side
  failures is `otp_delivery_total{provider="sms_ru",status="failed"}`
  (emitted by `SmsRuSender` on every catch path). Combine with
  `otp_delivery_fallback_total{from="sms_ru"}` from `business.yml`
  for the cascade view (degraded → secondary channel). The SMS.ru API
  returns the remaining `balance` on every response; capturing that
  into a `sms_ru_balance` Micrometer gauge is a future improvement —
  until then, monitor balance directly from the SMS.ru cabinet
  dashboard.

## Rotation

API ID rotation per `docs/secrets-rotation.md` "External API tokens":
Cabinet → Settings → API → "Generate new" → swap in Lockbox →
restart. Old API ID deactivates immediately.

## See also

- SMS.ru API: https://sms.ru/api/send
