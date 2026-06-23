# Tier 2 enablement runbook

How to turn on the Tier 2 features that ship **built but dark** (default-OFF flags). Each feature is
double-gated: a **backend** flag (404s / nulls the endpoint) AND a **frontend** flag (hides the page /
section). Both must be on together. Nothing renders or responds until a deliberate flip — verified
2026-06-23.

> **Two flag mechanics you MUST know:**
> - **Backend** (`app.*.enabled`) — read by `@ConfigurationProperties` at **startup**. Set the env
>   var and **restart the backend** to apply. NOT hot-reloadable.
> - **Frontend** (`NEXT_PUBLIC_*`) — **build-time-inlined** by Next.js. Flipping the env var requires
>   a **frontend rebuild + redeploy**, not just an env change. Verify the live value via
>   `GET /api/runtime-config`.
> - Turn the **pair** on together, or you get a half-feature (FE on / BE 404, or FE hidden / BE live).

## The five features

| Feature | Backend flag (env var) | Frontend flag (env var) | Surface | Money? |
|---|---|---|---|---|
| Налог-копилка (#6) | `app.tax.enabled` (`APP_TAX_ENABLED`) | `NEXT_PUBLIC_TAX_ENABLED` | `/master/tax` | none (displayed reserve) |
| AI-контент-студия (#2) | `app.content.enabled` (`APP_CONTENT_ENABLED`) | `NEXT_PUBLIC_CONTENT_ENABLED` | `/master/content` | none (post text) |
| Demand heatmap (#10) | `app.demand.enabled` (`APP_DEMAND_ENABLED`) | `NEXT_PUBLIC_DEMAND_ENABLED` | `/master/demand` | none (analytics) |
| Абонемент-выдача (#8) | `app.packages.manual-issue.enabled` (`APP_PACKAGES_MANUAL_ISSUE_ENABLED`) | `NEXT_PUBLIC_PACKAGE_ISSUE_ENABLED` | client-card «Выдать абонемент» | none (cash, master collects) |
| Депозит-по-риску (#1) | `app.deposit.risk.enabled` (`APP_DEPOSIT_RISK_ENABLED`) | — (BE-gated; badge auto-hides) | ClientPicker + CRM badge | none (signal only) |

All five are **rail-independent**: none collects or holds money, so they can be enabled **ahead of the
payments rail**. Deposit-risk is the only one with a FE that is backend-gated only — the badge appears
automatically once the backend returns a non-null signal.

## Recommended enablement order (canary → broad)

1. **Demand heatmap** — lowest risk (read-only analytics, no side effects). Flip both flags, restart BE,
   rebuild FE, verify the page renders.
2. **AI-контент-студия** — generates RU templates (no LLM yet). Verify captions + the `{link}`/QR. The
   real LLM is a separate step (swap the `ContentGenerationPort` bean for a YandexGPT/GigaChat impl).
3. **Налог-копилка** — re-confirm the НПД constants before enabling (`TaxReserveService`: 4%/3%,
   10 000 ₽ deduction, 2 400 000 ₽ ceiling, 28th-of-next-month). It's a displayed estimate, no money.
4. **Депозит-по-риску (signal)** — flip `app.deposit.risk.enabled`. The badge shows risk at booking
   time. The deposit **charge** stays off (it follows `app.payments.enabled`, see below).
5. **Абонемент-выдача** — cash/off-platform abonements. The master collects cash; the platform only
   records the package. Online package **purchase** stays off (payments-gated).

Prefer a canary cohort (allowlisted masters) where the surface supports it, watch logs, then broaden.

## Verification after each flip

- Backend live: `GET` the endpoint as a MASTER → **200** (was 404). e.g. `GET /api/v1/app/masters/me/demand`.
- Frontend live: the nav item appears and the page renders (not the branded 404); `GET /api/runtime-config`
  shows the `NEXT_PUBLIC_*` value baked into the deployed bundle.
- Off path still safe on other hosts: `/tax` `/content` `/demand` reject (404) on client/admin/support.

## ⚖️ Legal gate — DO NOT cross without the payments rail

These five are safe to enable (no custody, no license). What is **NOT** safe to enable without first
structuring the payment rail:

- The deposit **charge**, online **абонемент purchase**, **чаевые** — anything that collects money.
- In RU these require working with third-party money under **161-ФЗ**: use a **номинальный счёт** (the
  money belongs to the masters, off the platform's balance) + **расщепление/сплит** via the acquiring
  bank (T-Bank) + чеки (54/103-ФЗ). **Never hold master money on the platform's own account.**
- Today the rail is OFF (`app.payments.enabled=false`); payouts already delegate to a
  `PayoutProviderPort` (the bank holds + pays). Keep money-collection flags off until the nominal-account
  structure is live.

## Rollback

Set the flag(s) back to `false`. Backend: restart. Frontend: rebuild + redeploy (or, faster, the backend
flag alone 404s every endpoint regardless of a stale FE — that is the hard kill-switch).
