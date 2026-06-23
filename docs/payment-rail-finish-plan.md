# Payment rail — audit + finish-to-top-level plan

Recorded 2026-06-23 after a full audit of `com.qleex.payments`. The rail is **~80% built and
production-grade on money-IN**; this captures exactly what remains and what each piece depends on, so
it can be executed deliberately later. Everything stays behind `app.payments.enabled` /
`app.payouts.enabled` (both default OFF).

## What is DONE (top-level, no work needed)

- **Money-IN: DEPOSIT (no-show shield) + TIP (чаевые)** — `PaymentCreationService.initiateDeposit` /
  `initiateTip`, full idempotency (3 layers), two-phase persist, capture/void/refund decision tree.
- **Real T-Bank acquiring client** — `provider/TBankPaymentProviderPort` (Init/Charge/Confirm/Cancel/
  refund/GetState/AddCard, COF/Recurrent, CircuitBreaker + Bulkhead + retry, full status mapping).
- **Webhooks** — `POST /webhooks/tbank`: T-Bank **token** signature verify (constant-time), async state
  machine (`WebhookProcessor`), retry + exponential backoff + dead-letter, replay-dedup, phantom guard.
- **Fiscal model (54-ФЗ)** — `fiscal/Fiscal.kt` (Receipt/Items/tax enums) + `PaymentReceiptBuilder`,
  wired into the provider's OFD pipeline. (Disabled by default; see Gap D.)
- **Payout ORCHESTRATION** — `payout/PayoutService` (pending→process→reconcile→retry, hold, VERIFIED
  gate, race-safe), schedulers, AES-256-GCM encryption, admin verify/reject, master summaries, ledger.
- **Flag-gating** — `PaymentsFeatureFlag.require`, `@OnPaymentsEnabled`, `PaymentProviderValidator`
  (prod hard-fail if enabled+STUB). Two independent gates: payments + payouts.

## The GAPS + finish-plan

### Gap A — Покупки онлайн (абонемент + gift-card) → booking-nullable refactor `[IN-CODE, MAJOR]`
**Problem.** `Payment.booking` is `@JoinColumn(nullable = false)` — the whole payment model is
booking-centric. `PackageService.purchasePackage` (`PackageService.kt:112`) and
`GiftCardService.purchase` (`GiftCardService.kt:34`) currently mint ACTIVE balance **for free**, only
`paymentsFlag.require(...)` to fail-closed. `PaymentRole.PACKAGE_PURCHASE` / `GIFT_CARD_PURCHASE` exist
+ are receipt-handled, but there is **no `initiatePackage` / `initiateGiftCard`** charge method.

**Why it's major.** `payment.booking` is dereferenced non-null across many hot paths (webhook
processor, reconciliation, fee calc, receipt builder, payout pending-creation). Making it nullable is
high-blast-radius on the money path — directly analogous to the pair-chat `thread.booking` nullable
refactor. **Must be phased + characterization-tested, and NOT done while a parallel session is editing
payment files.**

**Phased plan (mirror the pair-chat playbook):**
1. **Phase 0 — migration + entity (inert).** `ALTER payments.booking_id DROP NOT NULL`; add a
   purchase target — either `client_package_id` / `gift_card_id` nullable FKs, or a polymorphic
   `(purchase_type, purchase_id)`; CHECK `(booking_id IS NOT NULL) OR (purchase target set)`.
   `Payment.booking: Booking?`. Add a `target()` helper (booking master/client OR the purchase's).
2. **Phase 1 — booking-null-safety refactor (ZERO behavior change).** Extract a private
   `chargeInto(payment, …)` from `initiateDeposit`. Make every `payment.booking.*` deref go through a
   resolver that works for both. Characterization tests: snapshot webhook/reconcile/receipt/payout-
   pending on booking fixtures BEFORE, assert identical AFTER. Guard: no existing rows with null
   booking → behavior is provably unchanged. Ships alone, bisectable.
3. **Phase 2 — initiatePackage / initiateGiftCard.** New `PENDING_PAYMENT` status on
   `ClientPackage` / gift card; create payment (mirror `initiateTip`), activate the
   package/card **only on the CAPTURED webhook** (`WebhookProcessor`). Refund → revoke. Idempotent.
4. **Phase 3 — FE.** Wire the existing `/packages` purchase + gift-card buy buttons (already
   `paymentsFlag`-gated) to the new initiate endpoints.
**Gate:** `app.payments.enabled` (already). + a quiet tree (no parallel payment-file edits).

### Gap B — Payout provider (`TBankPayoutProvider`) `[NEEDS EXTERNAL SPEC + ARCH DECISION]`
**Problem.** `payout/PayoutConfig.kt:27` — `"TBANK"` and the `else` branch BOTH return
`StubPayoutProvider`; `TBankPayoutProvider` **does not exist**. Masters can never actually be paid.
**Blockers (not pure code):**
- Need the **T-Bank payout / СБП-E2C API spec** to implement `PayoutProviderPort.submitPayout` +
  `getOperationStatus` for real.
- **Architectural/legal (see Gap C):** the current model is *gross-charge-to-platform → separate
  payout-from-platform*, which is the money-holding problem. The correct RU model is a **nominal
  account + acquirer-side split** — in which case there is no separate payout-from-our-account at all.
  Building a gross-payout provider would implement the legally-wrong model.
**Do NOT build the gross-payout provider.** Resolve Gap C first, then implement the provider that fits
the chosen structure. `PayoutConfig` `else` should also **fail** on an unknown provider, not silently
degrade to stub.

### Gap C — Номинальный счёт / split `[EXTERNAL: bank product + legal]`
No nominal-account / split / расщепление concept anywhere (grep = 0). For a RU marketplace, third-party
money is 161-ФЗ: use a **номинальный счёт** (money belongs to masters, off the platform balance) +
**сплит** via the acquirer (T-Bank marketplace acquiring) + чеки (54/103-ФЗ). This is a T-Bank product
+ contract + юр-structure decision — **the gate for ALL money-collection enablement** (deposit charge,
tips, абонемент/gift-card purchase). Until it's chosen, keep money-collection flags OFF.

### Gap D — Fiscal enablement `[CONFIG + EXTERNAL OFD]`
`TBankProperties.receiptEnabled = false` default — already env-bindable via
`APP_PAYMENTS_TBANK_RECEIPT_ENABLED` (Spring relaxed binding; optionally document in application.yml).
`taxation` defaults USN_INCOME; tax rate hardcoded `NONE` in `PaymentReceiptBuilder:108` (fine for
самозанятые/УСН-без-НДС; no ОСН/VAT path). **External:** OFD registration with T-Bank before flipping.
Minor in-code: a metric when a receipt is skipped for missing email/phone (`PaymentReceiptBuilder:60`).

### Lower-severity in-code gaps (do alongside A)
- `PaymentRole.REMAINING` (доплата) — receipt-handled but no `initiate*` / caller. Either wire a
  "pay the remainder online" flow or remove the enum value.
- **Mixed-payment fiscalization** — the only literal `TODO` (`TBankPaymentProviderPort.kt:591`,
  `qx-fiscal-mixed-payments`): all items summed as `Electronic`; no Cash+Electronic split. Blocks a
  correct DEPOSIT_PLUS_CASH receipt; needs a field on `Receipt`.
- `getPaymentDetails` returns `metadata=emptyMap()` / `recipientAccountId=null` for T-Bank (GetState
  has no DATA), which weakens `PaymentVerification` booking/recipient checks — acceptable but note it.
- `getCardList` / `getPaymentMethodDetails` degraded (card last4/expiry only via webhook) — wire when a
  card-display surface is built.

## Recommended sequence

1. **Decide Gap C** (nominal account vs split) — это разблокирует и выплаты, и enablement money-IN.
2. **Gap A** when a payment-file-quiet window opens — the booking-nullable refactor (phased), gives
   абонемент/gift-card online purchase. Pure-code, but major; needs the phased plan + char-tests.
3. **Gap B** once C is decided and the T-Bank payout/СБП spec is in hand.
4. **Gap D** when registering OFD; + the lower-severity in-code items alongside A.

## Legal invariant (do not violate)

Никогда не держать деньги мастеров на счёте платформы. Любая money-collection фича включается только
после номинального-счёта + сплита (Gap C). Money-IN код (депозит/чаевые/покупки) может существовать за
флагом OFF — это не нарушение; нарушение = включить сбор денег без номинальной структуры.
