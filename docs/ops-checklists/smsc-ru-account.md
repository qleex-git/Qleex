# SMSC.ru — primary OTP delivery (REST API)

**I-block**: I27-9
**Effort**: ~3-7 business days (юрлицо verification + sender approval)
**Pre-requisites**: registered legal entity, ИНН, OGRN
**Cost**: pay-as-you-go ~5.7-11.1₽/SMS depending on operator (МТС 5.70, Yota 3.80-5.75, Tele2 7.83-9, Мегафон 10.30-11.10, Билайн 8.80 без бренда). 20 000 free SMS на стартовом балансе для тестов.

Switched from sms.ru on 2026-05-09 (see `~/.claude/plans/kind-roaming-cherny.md`). Used as the primary path when Telegram Gateway is unavailable or the user has no Telegram. Telegram Gateway → smsc.ru fallback chain stays in `PhoneCodeDeliveryService`.

## Pre-flight

- [ ] Decide sender ID ("имя отправителя"): default candidate `Qleex`.
      Russian regulators (Минцифры) require ID approval per operator —
      МТС / Мегафон / Билайн / Tele2 each review independently.
      Rejected IDs come back as "недостаточная узнаваемость" if the
      brand has no public web presence.
- [ ] Have public-offer + privacy policy live at `qleex.com/legal/*`
      before applying — reviewers click these.

## Walkthrough

1. Open https://smsc.ru → "Регистрация".
2. Choose "Юридическое лицо". Enter ИНН — smsc.ru auto-pulls company
   name from ЕГРЮЛ.
3. Director name + contact phone (verified via OTP).
4. Verify the **20 000 free SMS** starting balance: cabinet → "Баланс"
   header should show ~20 000 ₽ (1₽/SMS test rate during the bonus
   period). Anything lower = bonus expired or not granted; contact
   support before going further.
5. After signup → cabinet → "Настройки" → "Имена отправителей" →
   "Добавить".
   - Имя: `Qleex`.
   - Тип услуги: "сервисные/информационные" (transactional, NOT
     marketing — different SLA + reduced regulator scrutiny).
   - Поясние: "OTP-коды для авторизации пользователей платформы
     записи к мастерам красоты qleex.com".
   - Привязка к сайту: `https://qleex.com`.
6. Submit → 1-3 business days for smsc.ru to forward to operators.
   Each operator independently approves; expect staggered green-lights.
7. Once at least МТС + один из (Мегафон/Билайн/Tele2) approved →
   service is usable. Get **API key** from cabinet → "Настройки" →
   "API" → "Создать новый ключ" (NOT login+password — apikey is
   independently revocable).

## Map results to env vars

| smsc.ru cabinet | `.env.prod` / Lockbox |
|---|---|
| API key | `SMSC_RU_APIKEY` |
| Sender ID | `SMSC_RU_SENDER=Qleex` |
| (toggle) | `SMSC_RU_ENABLED=true` |

## Verification

```bash
# 1. Live test send (~5.7-11.1 ₽ depending on carrier — covered by
#    the 20 000-message bonus during initial QA)
curl -X POST https://smsc.ru/rest/send/ \
  -H 'Content-Type: application/json' \
  -d '{
    "apikey":"'$SMSC_RU_APIKEY'",
    "phones":"+79991234567",
    "mes":"Qleex test проверка",
    "sender":"Qleex",
    "fmt":3
  }'
# Expected (success):
#   {"id":12345,"cnt":1,"cost":"5.70","balance":"19994.30"}
# Failures map to {"error":"...","error_code":<1..9>}.

# 2. Backend send via real flow
# Trigger phone OTP from a real account → SMS arrives within 60s
# from sender "Qleex".
```

## Common pitfalls

- **Sender rejection** ("низкая узнаваемость"): operators sometimes
  reject the alphanumeric ID. Workaround: drop `sender` from the
  request — smsc.ru defaults to a numeric short code (operator-specific)
  with delivery 5-15 min slower. Re-apply for branded ID after public
  launch when traffic is visible.
- **MNP (number portability)**: a phone ported between operators may
  be temporarily unreachable. Backend's Resilience4j retry handles
  this; one missed OTP reattempts.
- **Quota exhaustion**: pre-paid balance drops to 0 → silent failures.
  Set up auto-recharge in cabinet. The canonical metric for SMS-side
  failures is `otp_delivery_total{provider="smsc_ru",status="failed"}`
  (emitted by `SmscRuSender` on every catch path). Combine with
  `otp_delivery_fallback_total{from="tg_gateway",to="smsc_ru"}` from
  `business.yml` for the cascade view (TG-Gateway → SMS fallback).
  smsc.ru returns the remaining `balance` on every successful response
  — capturing it into a `sms_balance` Micrometer gauge is a future
  improvement; until then, monitor balance in the smsc.ru cabinet.
- **error_code 1 ("invalid login or password")**: the apikey is
  scoped to the IP ranges set in cabinet → API → "Дополнительно".
  After prod VM rollout, add the VM IP to the allowlist (or use "*"
  while debugging). Keep apikey rotation in `secrets-rotation.md`.

## Rotation

apikey rotation per `docs/secrets-rotation.md` "External API tokens":
Cabinet → Настройки → API → "Создать новый ключ" → swap in Lockbox →
restart. Old key remains valid until you click "Удалить" on it —
useful for blue/green rotation; delete the old one after the new
key is verified working.

## See also

- smsc.ru REST API: https://smsc.ru/api/http/
- Pricing breakdown: https://smsc.ru/tariffs/
