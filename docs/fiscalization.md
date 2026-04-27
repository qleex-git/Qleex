# Фискализация (54-ФЗ) через T-Bank эквайринг

> **Status**: code DONE 2026-04-28 для Init/Confirm/Cancel Receipt; ops/legal review pending; SendClosingReceipt wiring deferred (см. ниже).

## Контекст

Все безналичные платежи Qleex проходят через **T-Bank Эквайринг** (`/v2/Init` → optional `/v2/Confirm` → `/v2/Cancel`). По 54-ФЗ при каждом платеже клиенту обязан быть отправлен **онлайн-чек ОФД**.

T-Bank предоставляет фискализацию как часть эквайринга — **облачная касса T-Bank** формирует чек и отправляет в ОФД (а тот — клиенту по email/SMS). Нам не нужна своя ККТ-касса; достаточно передавать `Receipt` в API-вызовах.

## Ответственные субъекты

**Qleex как платформа**: принимает платёж на свой расчётный счёт (split-payments на мастеров пока не реализованы), значит в роли мерчанта-получателя — Qleex.

**Налогообложение Qleex** (выбирается перед регистрацией T-Bank терминала):

| Режим | T-Bank `Taxation` | Когда подходит |
|-------|-------------------|----------------|
| УСН доходы | `usn_income` | **Default**: типичный режим IT-стартапа на старте |
| УСН доходы минус расходы | `usn_income_outcome` | Если есть существенные расходы (зарплаты, маркетинг, инфра) |
| ОСН | `osn` | Если оборот >450 млн ₽ или есть НДС-партнёры |
| Патент | `patent` | Только для ИП с локальным патентом — вряд ли подойдёт |

Конфигурация: `app.payments.tbank.taxation` в `application-prod.yml` (default: `usn_income`).

> ⚠️ **Legal review needed (ops)**: подтвердить с бухгалтером Qleex выбранный режим перед регистрацией T-Bank терминала. После регистрации — `Taxation` фиксирована на уровне терминала.

**Самозанятые мастера**: они получают свою долю **post-payout** на личную карту (вне Qleex). Чек «за услугу» от мастера клиенту мастер пробивает сам через приложение «Мой налог» — **это его обязанность как самозанятого**. Qleex чек НЕ заменяет.

Чек Qleex клиенту = «Покупка услуги через платформу Qleex», за которую клиент платит платформе. Это чек **платформенного агрегатора**.

## Структура Receipt (T-Bank API)

> Source: <https://developer.tbank.ru/eacq/api/init> (verified 2026-04-28).

```json
{
  "Receipt": {
    "Email": "client@example.com",         // ИЛИ Phone — один из двух обязателен
    "Phone": "+79991234567",
    "Taxation": "usn_income",
    "Items": [
      {
        "Name": "Депозит: Маникюр",         // ≤128 символов
        "Price": 50000,                     // в копейках
        "Quantity": 1,
        "Amount": 50000,                    // = Price × Quantity
        "Tax": "none",                      // НДС: none для УСН без НДС
        "PaymentMethod": "prepayment",      // см. таблицу ниже
        "PaymentObject": "payment"          // см. таблицу ниже
      }
    ]
  }
}
```

### Маппинг PaymentRole → PaymentMethod / PaymentObject

| PaymentRole | PaymentMethod | PaymentObject | Логика |
|-------------|---------------|---------------|--------|
| `DEPOSIT` | `prepayment` | `payment` | Частичная предоплата (аванс) перед услугой |
| `REMAINING` | `full_payment` | `service` | Доплата при оказанной услуге |
| `TIP` | `full_payment` | `service` | Чаевые post-service |
| `GIFT_CARD_PURCHASE` | `full_payment` | `payment` | Покупка сертификата = аванс на будущие услуги |
| `PACKAGE_PURCHASE` | `full_payment` | `payment` | Аналогично сертификату |

Реализация: `PaymentReceiptBuilder.kt`.

### Tax (ставка НДС)

Qleex/самозанятые на УСН → `Tax = "none"` (без НДС). При переходе на ОСН — `vat22` (РФ ставка 22% с 2026).

Все enum-константы соответствуют T-Bank API spec (`ReceiptTaxRate.wireValue`).

## Flow платежа

```
┌─ Init                 (Receipt: prepayment / full_payment, см. mapping)
│  ├─ One-stage (capture=true): сразу → CONFIRMED → ОФД пробивает чек
│  └─ Two-stage (capture=false): → AUTHORIZED → ждём Confirm
│
├─ Confirm              (Receipt: priority над Init)
│  └─ AUTHORIZED → CONFIRMED → ОФД пробивает чек (приоритет — Confirm-чек)
│
├─ SendClosingReceipt   (закрывающий чек, обязателен для prepayment/advance/full_prepayment)
│  └─ Услуга оказана (booking COMPLETED) → ОФД пробивает «закрывающий» чек
│     Для DEPOSIT: переход prepayment → full_payment.
│     ⚠️ Wiring TODO (см. Limitations).
│
└─ Cancel               (Receipt: возвратный чек)
   ├─ Полная отмена: Receipt не передаётся (T-Bank автоматически отменяет всё)
   └─ Частичная: Items только возвращаемых позиций
```

### Init Receipt

Метод: `TBankPaymentProviderPort.createPayment` (см. `TBankPaymentProviderPort.kt:89`).

Receipt строится в `PaymentReceiptBuilder.buildForCreate(booking, amountKopecks, role)` и передаётся в `CreatePaymentRequest.receipt`. Если у клиента нет ни email, ни phone в `user_auth_identities` — Receipt = null, чек не пробивается, в логе появляется WARN с `client.id`. Это критическое событие для observability — мониторим частоту через Sentry.

### Confirm Receipt (priority для two-stage)

T-Bank спека: «При двухстадийном платеже приоритетным будет считаться чек, который был передан в методе Подтвердить списание». Реализация в `PaymentService.capturePayment` строит тот же Receipt что в Init (с актуальной capture-суммой) и передаёт в `providerPort.capturePayment(externalId, amountKopecks, idempotencyKey, receipt)`.

### Cancel Receipt (возвратный чек)

При полной отмене (void для AUTHORIZED) Receipt не нужен. При частичной отмене / refund — обязательно передать items с возвращаемой суммой (тип чека «возврат прихода» T-Bank проставляет автоматически).

Реализация в `PaymentRefundService.refundPayment` / `refundDeposit` через `PaymentReceiptBuilder.buildForRefund(booking, amountKopecks, role)`. Имя позиции префиксируется `"Возврат: "`.

### SendClosingReceipt (закрывающий чек) — **wiring TODO**

T-Bank API: `/v2/SendClosingReceipt`. Метод определён в `PaymentProviderPort.sendClosingReceipt` и реализован в `TBankPaymentProviderPort.sendClosingReceipt`.

**Когда нужен**: если в Init/Confirm Receipt был хотя бы один item с `PaymentMethod` ∈ `{prepayment, full_prepayment, advance}` — нужен закрывающий чек когда услуга оказана.

**Наш случай**: для каждого DEPOSIT-платежа (т.к. `prepayment`) — после `BookingService.complete()` нужно вызвать `sendClosingReceipt(externalId, closingReceipt)` с `PaymentMethod=full_payment`.

**Почему deferred**: безопасный wiring требует:
1. Идемпотентности на уровне БД (новая колонка `payment.closing_receipt_sent_at`) — иначе при retry/двойном вызове `complete()` чек пробьётся дважды → налоговое расхождение.
2. Async/outbox-паттерна (если ОФД лежит — закрытие не должно блокировать UX `complete()`).
3. Реакции на ошибку ОФД: alert + audit + ручное вмешательство (нельзя автоматически ретрая закрывающий чек без верификации).

См. отдельную задачу W2.5+ или новую I-задачу в `infra-plan.md`. До wiring — налоговая claim к Qleex теоретически возможна за «незакрытые авансы», но при УСН (доход признаётся в момент Init) практический риск минимален; плюс T-Bank ОФД отправляет первичный чек об авансе, что покрывает 54-ФЗ для customer-side compliance.

## Конфигурация

`application.yml` / env vars:

```yaml
app:
  payments:
    tbank:
      taxation: ${TBANK_TAXATION:usn_income}    # osn | usn_income | usn_income_outcome | patent | esn
      receipt-enabled: ${TBANK_RECEIPT_ENABLED:true}
```

`receipt-enabled=false` отключает построение Receipt во ВСЕХ методах (Init/Confirm/Cancel/SendClosingReceipt). Использовать только если ОФД ещё не подключён к T-Bank терминалу — иначе Init будет падать с ошибкой «Receipt обязателен, если подключена онлайн-касса».

## Email / Phone клиента

Берутся из `user_auth_identities` (priority: EMAIL > PHONE). Если у клиента ни одного — Receipt не строится, чек не пробивается, WARN в логе. Это происходит для:
- ADMIN/SUPPORT тестовых аккаунтов без явного auth identity.
- Клиентов, авторизованных только через Telegram (нет EMAIL и PHONE) — теоретически такой кейс возможен, в проде нужно валидировать на уровне registration flow.

## Escalation при ошибке ОФД

T-Bank возвращает Init с error code, если ОФД отверг Receipt (например, неверная Tax-ставка для Taxation, превышен лимит Items, невалидный Email format). В коде:

1. `BusinessRuleException` бросается в `TBankPaymentProviderPort.createPayment` с T-Bank error code + message → `PaymentCreationService` ловит → логирует ERROR + audit `PROVIDER_CALL_FAILED` → платёж в БД остаётся в `CREATING` → ретрай через `CreatePaymentRetryScheduler`.
2. Если ретрай не помог → платёж переходит в `FAILED` → клиент видит ошибку оплаты на фронте.

**Метрики для мониторинга**:
- `payments.create.errors{provider="TBANK", errorCode=...}` — нужно завести Grafana panel с фильтром по errorCode (см. T-Bank error reference).
- WARN-логи `PaymentReceiptBuilder: no email/phone for client {id}` — если стабильно растут, registration flow требует фикса (форсить email/phone опционально или сразу).

## Тестовый T-Bank терминал

Sandbox: `https://rest-api-test.tinkoff.ru` (см. `TBankProperties.allowedPaymentHosts`). Проверка Receipt-flow:

```bash
curl https://rest-api-test.tinkoff.ru/v2/Init \
  -H 'Content-Type: application/json' \
  -d '{
    "TerminalKey": "TestTerminal",
    "Amount": 10000,
    "OrderId": "test-001",
    "Token": "...",
    "Receipt": {
      "Email": "test@example.com",
      "Taxation": "usn_income",
      "Items": [{ "Name": "Тест", "Price": 10000, "Quantity": 1, "Amount": 10000,
                  "Tax": "none", "PaymentMethod": "prepayment", "PaymentObject": "payment" }]
    }
  }'
```

Ожидаемый ответ: `{"Success": true, "PaymentId": "...", "PaymentURL": "..."}`. Если `Success: false` + `ErrorCode` → проверить:
- `ErrorCode 308` — Email неверный формат
- `ErrorCode 309` — Tax/PaymentMethod/PaymentObject вне enum
- `ErrorCode 310` — Items суммарно ≠ Amount

## Документация T-Bank (актуально на 2026-04)

- API Init: <https://developer.tbank.ru/eacq/api/init>
- API Confirm: <https://developer.tbank.ru/eacq/api/confirm>
- API Cancel: <https://developer.tbank.ru/eacq/api/cancel>
- API SendClosingReceipt: <https://developer.tbank.ru/eacq/api/send-closing-receipt>
- Сценарий фискализации: <https://developer.tbank.ru/eacq/scenarios/fiscalization/>

## Изменения в коде (диф)

| Файл | Изменение |
|------|-----------|
| `payments/provider/ProviderModels.kt` | + `Receipt`, `ReceiptItem`, `ReceiptTaxation`, `ReceiptTaxRate`, `ReceiptPaymentMethod`, `ReceiptPaymentObject`; + `receipt: Receipt?` в `CreatePaymentRequest` и `RefundRequest` |
| `payments/provider/TBankProperties.kt` | + `taxation: String = "usn_income"`, + `receiptEnabled: Boolean = true` |
| `payments/provider/TBankPaymentProviderPort.kt` | Init/Confirm/Cancel передают Receipt; добавлен `sendClosingReceipt`; `buildReceiptMap` helper |
| `payments/provider/PaymentProviderPort.kt` | + параметр `receipt` в `capturePayment`; + `sendClosingReceipt` метод |
| `payments/provider/StubPaymentProviderPort.kt` | Реализация stub-методов |
| `payments/PaymentReceiptBuilder.kt` | **NEW** — provider-agnostic builder Receipt из Booking + PaymentRole |
| `payments/PaymentCreationService.kt` | Все 6 callsite `CreatePaymentRequest` строят Receipt через builder |
| `payments/PaymentService.kt` | `capturePayment` / `partialCapture` строят Confirm-Receipt |
| `payments/PaymentRefundService.kt` | `refundDeposit` / `refundPayment` строят Refund-Receipt |
| `test/.../PaymentReceiptBuilderTest.kt` | **NEW** — 14 unit-тестов на builder |
| `test/.../TBankPaymentProviderPortTest.kt` | + 12 тестов на wire-format mapping и invariants |
