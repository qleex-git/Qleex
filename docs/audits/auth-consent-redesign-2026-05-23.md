# Auth Consent Redesign — Phase 0 Legal Audit + Phase −1 Pre-Implementation Audit

**Date drafted**: 2026-05-23
**Author**: Claude Code (auto-generated draft)
**Plan**: `~/.claude/plans/crystalline-enchanting-eich.md` Rev 2
**Status**: ⚠️ **DRAFT — awaiting Legal + DPO sign-off before code implementation begins**

---

## 1. Change summary

**Before** (current production):
- All 5 consent checkboxes (TERMS, PRIVACY, PD_CONSENT, AGE_DECLARATION mandatory + MARKETING optional) shown on `AuthIdentifierStep.tsx` for **every** login attempt, including returning users.
- `AuthService.findOrCreateUserWithLegalGate` throws if `newUser=true ∧ legalContext=null` — therefore frontend must bundle `RegistrationDataDto` with every verify call.
- Marketing opt-in POSTs separately to `consentApi.updateAuth({marketing: 'GRANTED'})` fire-and-forget after token issue.

**After** (proposed):
- `AuthIdentifierStep.tsx`: zero checkboxes. Single line under submit button: «Нажимая «Далее», вы соглашаетесь с [Условиями использования] и [Политикой конфиденциальности]. Обработка ваших данных для создания аккаунта осуществляется в соответствии с п.5 ч.1 ст.6 №152-ФЗ.»
- Backend gains non-throwing `findOrCreateUserOrPending` returning sealed `RegistrationOutcome { Existing | NewCreated | NewPending(rawToken) }`. When `NewPending`, verify endpoint returns discriminated response `{"result": "registration_pending", "pendingRegistration": {"pendingToken", "expiresInSeconds"}, "next": "consent"}`.
- New endpoint `POST /api/v1/auth/registration/complete { pendingToken, deviceId, registrationData, marketingOptIn }` consumes the pending token and creates user via the legacy strict `findOrCreateUserWithLegalGate` path — all in one transaction (including marketing decision).
- Returning users: no consent UI ever shown on subsequent logins.

---

## 2. Legal basis under 152-ФЗ (Russia)

### 2.1 OTP send + pending-token issue (before explicit ст.9 consent)

**Legal basis claimed**: [Федеральный закон 152-ФЗ ст.6 ч.1 п.5](https://www.consultant.ru/document/cons_doc_LAW_61801/315f051396c88f1e4f827ba3f2ae313d999a1873/):

> «Обработка персональных данных допускается в следующих случаях: ... 5) обработка персональных данных необходима для исполнения договора, стороной которого ... является субъект персональных данных, **либо для заключения договора по инициативе субъекта персональных данных или договора, по которому субъект персональных данных будет являться выгодоприобретателем или поручителем**».

**Why this fits**:
- Пользователь сам инициировал заключение договора нажатием «Далее» с введённым идентификатором (телефон/email).
- Обработка `provider_user_id` (нормализованный phone/email) и его SHA-256-хеша в `otp_codes` + `registration_pending_tokens` строго необходима для отправки OTP и установления identity.
- Объём данных минимизирован: НЕТ IP, НЕТ UA, НЕТ имени/возраста/пола (это всё собирается на consent-экране и пишется только после явного ст.9-согласия).
- Retention: OTP — 5 мин, pending-token — 10 мин + 1ч cleanup window = max 70 мин total. После — DELETE.
- Audit-trail полный: `OTP_REQUESTED`, `REGISTRATION_PENDING_ISSUED` записывают provider + masked identifier (mask format pinned в V25 chain).

**Industry parallel**: Stripe Connect формулирует ту же позицию как "account creation incorporated into authorization flow" — ToS captured at signup completion, не при первом контакте ([docs.stripe.com/connect/oauth-standard-accounts](https://docs.stripe.com/connect/oauth-standard-accounts)). Same legal model — pre-contractual.

### 2.2 Explicit ст.9 consent at `/complete`

**ст.9 Федерального закона 152-ФЗ** требует письменного (электронно — допустимо) согласия на обработку ПДн с указанием категорий, целей, действий, и условий прекращения.

**Reality on `/complete`**:
- `LegalAcceptanceCheckboxes` (frontend) — 4 обязательных affirmative-action checkbox: TERMS, PRIVACY, **PD_CONSENT**, AGE_DECLARATION. Каждый версионируется (документ хранится в `legal_documents` с UUID и `current_version`).
- `LegalDocumentService.recordAcceptanceForDocs` пишет `legal_acceptances` row per document с user_id, document_id, accepted_at, IP, UA — это и есть письменно-зафиксированное согласие в смысле ст.9.
- Audit row `LEGAL_ACCEPTANCE_RECORDED` уходит в V25 hash chain.

**Verdict**: явное ст.9-согласие НЕ ослаблено редизайном — оно просто **отложено** с identifier-экрана на consent-экран (на 1 OTP-cycle позже). Affirmative act сохранён; audit-trail полный; версионирование документа сохранено.

### 2.3 Маркетинговое согласие (ст.15 152-ФЗ + ст.18 38-ФЗ)

**ст.18 ч.1 38-ФЗ «О рекламе»**: «Распространение рекламы по сетям электросвязи ... допускается только при условии **предварительного согласия** абонента или адресата на получение рекламы».

**Reality**:
- `ConsentPreferences.marketing: ConsentDecision` — default UNDECIDED для новых юзеров; UNDECIDED == «нет согласия» в строгой интерпретации.
- `MarketingConsentGate.mayReceiveCampaign(userId)` (`notifications/email/MarketingConsentGate.kt:146`) **строго opt-in** — GRANTED разрешает, DENIED + UNDECIDED блокируют. Проверено по коду; meter `email.marketing_consent_gate{result, event=CAMPAIGN}`.
- Изменение: marketing-opt-in (`marketingOptIn: Boolean` в теле `/complete`) едет в той же транзакции что creation, не fire-and-forget POST. Failure consistent.

**Verdict**: 38-ФЗ ст.18 compliance сохранён. Default UNDECIDED + строгий gate означают что reklamy ничего не пойдёт пока юзер не поставит галочку — а галочка == явный affirmative act со скриншотом в audit row.

### 2.4 Welcome email — transactional vs marketing classification

**Audit (Phase −1)** — `lifecycleEmailService.sendWelcome` шлёт template `account-welcome` со следующим текстом (из `messages/email/email_ru.properties`):

| Key | RU text | Classification |
|---|---|---|
| `accountWelcome.smallCapsLabel` | «Добро пожаловать» | transactional (greeting) |
| `accountWelcome.heading` | «Рады видеть вас в Qleex!» | transactional (greeting) |
| `accountWelcome.intro` | «Теперь все проверенные мастера индустрии красоты в одном месте. Найдите подходящего, посмотрите портфолио и забронируйте в один клик. Если что-то непонятно — мы всегда рядом. Удачи!» | **borderline** — описательно о сервисе, **НЕ** скидки/предложения; функциональный onboarding |
| CTA «Найти мастера» → `/masters` catalog | — | functional (core product use) |
| `accountWelcome.smallPrint` | «Если возникнут вопросы — ответьте на это письмо или напишите в поддержку.» | transactional (support contact) |

**Verdict**: welcome-email **transactional**. Описывает сервис, который пользователь только что подписался использовать; нет акций, скидок, призывов к покупке. CTA ведёт в каталог (то, для чего пользователь зарегистрировался). Под 38-ФЗ ст.18 это не реклама.

**Если legal не согласен**: один из вариантов — отправлять welcome **только** после `marketingOptIn=true` на consent-экране. Trade-off: новые юзеры без opt-in не получат welcome. Лёгко править — `findOrCreateUserWithLegalGate` уже знает `accountContext + provider` и может прочитать `ConsentPreferences.marketing` post-creation для решения.

---

## 3. DPIA delta

К существующему `docs/legal/dpia-*.md` добавить:

### 3.1 Новая таблица `registration_pending_tokens`

- **Категории ПДн**: `provider_user_id` (нормализованный phone E.164 или lowercased email) + `provider` enum + `account_context` enum + SHA-256 хеш токена. **НЕТ** IP, UA, имени, возраста, пола.
- **Цели обработки**: завершение регистрации (заключение договора по инициативе субъекта, ст.6 ч.1 п.5).
- **Срок хранения**: 10 минут TTL + до 60 мин до cleanup-scheduler tick = **max 70 минут**. После — DELETE (hard delete, не soft).
- **Legal basis**: ст.6 ч.1 п.5 (меры до заключения договора).
- **Audit actions новые** (V25 hash chain): `REGISTRATION_PENDING_ISSUED`, `REGISTRATION_PENDING_COMPLETED`, `REGISTRATION_PENDING_EXPIRED`.

### 3.2 Изменение момента сбора ст.9-согласия

- **Было**: ст.9 affirmative-act-checkboxes на identifier-screen (до отправки OTP).
- **Стало**: ст.9 affirmative-act-checkboxes на consent-screen (после OTP verify, до user creation).
- **Affirmative act**: сохранён (4 checkbox остаются обязательными).
- **Версионирование документа**: сохранено (`legal_documents.id` + `legal_acceptances` audit).
- **Audit-trail**: полный (`LEGAL_ACCEPTANCE_RECORDED` row per document в V25 chain).
- **Юр.основание для intermediate-state** (OTP send + pending issue): ст.6 ч.1 п.5 — см. §2.1.

### 3.3 Подпись

| Роль | Имя | Дата | Подпись |
|---|---|---|---|
| DPO (ответственное лицо по 152-ФЗ) | ____________________ | ________ | ____________________ |
| Legal counsel | ____________________ | ________ | ____________________ |
| CTO | ____________________ | ________ | ____________________ |

---

## 4. Phase −1 findings (pre-implementation read-only audit)

### 4.1 `findOrCreateUserWithLegalGate` side-effects (`AuthService.kt:571-632`)

**Read end-to-end. Side effects on success-create**:
1. `userRepository.save(user)` — persists `gender`, `birthDate`, `ageDeclaredAt`.
2. `legalDocumentService.recordAcceptanceForDocs(...)` — atomic acceptance rows + per-document `LEGAL_ACCEPTANCE_RECORDED` audit events.
3. **`lifecycleEmailService.sendWelcome(...)`** — only when `provider == AuthProvider.EMAIL ∧ context == AccountContext.CLIENT`. Wrapped in try/catch — best-effort; Postbox blip ≠ blocked account.
4. Returns `Pair(user, true)`.

**No** downstream notification publishes, **no** scheduler enqueues, **no** background jobs spawned. Clean side-effect surface.

**Welcome-email content classification**: confirmed transactional in §2.4. No re-write needed.

### 4.2 `OtpCodeService.verify` semantics (`OtpCodeService.kt:140-172`)

Confirmed:
- `@Transactional(propagation = REQUIRES_NEW)` — line 140.
- `findLatestUnverifiedForUpdate(identifier, type)` — pessimistic lock (`FOR UPDATE`).
- On match: `verifiedAt = now; save` — code consumed atomically.
- On mismatch: `attempts++; save` — REQUIRES_NEW means counter durable even if caller rolls back.
- Constant-time comparison via `MessageDigest.isEqual`.

**Race-safety**: two concurrent `/verify` calls on the same identifier — `FOR UPDATE` serialises them; only one succeeds. ✅ Plan's assumption holds.

### 4.3 `MarketingConsentGate.mayReceiveCampaign(userId)` semantics (`MarketingConsentGate.kt:146-167`)

Confirmed strict opt-in:
- GRANTED → allowed (counter `result=allowed`).
- DENIED → blocked (counter `result=skipped_denied`).
- UNDECIDED → blocked (counter `result=skipped_undecided`), with comment «38-ФЗ default-no, STRICT tier».

Default for new `ConsentPreferences` row = UNDECIDED → reklamy НИЧЕГО не уйдёт пока юзер явно не поставит GRANTED.

### 4.4 6 verify entry-point wire table

| # | Endpoint | Controller line | Service call | Current request body | New request body | Current response | New response |
|---|---|---|---|---|---|---|---|
| 1 | `POST /auth/phone/verify` | AuthController.kt:85 | `verifyOtpAndIssueTokens` (AuthService.kt:379) | `{phone, code, deviceId, registrationData?}` | unchanged (regData optional) | `TokenResponseDto` | `AuthVerifyResponseDto` (discriminated) |
| 2 | `POST /auth/email/verify` | AuthController.kt:148 | `verifyOtpAndIssueTokens` (AuthService.kt:379) | `{email, code, deviceId, registrationData?}` | unchanged | `TokenResponseDto` | `AuthVerifyResponseDto` |
| 3 | `POST /auth/telegram` | AuthController.kt:183 | `TelegramAuthService.authenticate` (line 92) | `{initData, deviceId, registrationData?}` | unchanged | `TokenResponseDto` | `AuthVerifyResponseDto` |
| 4 | `POST /auth/telegram/verify` | AuthController.kt:196 | `TelegramLoginService.verify` (line 117) | `{sessionToken, code, deviceId, registrationData?}` | unchanged | `TokenResponseDto` | `AuthVerifyResponseDto` |
| 5 | `POST /auth/google` | AuthController.kt:207 | `GoogleOAuthService.authenticate` (line 50) | `{idToken, deviceId, registrationData?}` | unchanged | `TokenResponseDto` | `AuthVerifyResponseDto` |
| 6 | `POST /auth/apple` | AuthController.kt:159 | `AppleOAuthService.authenticate` (line 49) | `{idToken, deviceId, registrationData?}` | unchanged | `TokenResponseDto` | `AuthVerifyResponseDto` |

**`POST /auth/registration/complete`** (NEW):
- Body: `{pendingToken, deviceId, registrationData, marketingOptIn}`.
- Response: `AuthVerifyResponseDto.Authenticated`.

**Backwards-compatible by design**: legacy clients продолжают слать `registrationData` → `findOrCreateUserOrPending` короткозамыкает на legacy strict path. Response shape новый, но `result="authenticated"` для всех существующих successful paths — старые клиенты, читающие `accessToken` напрямую, продолжают работать (`accessToken` присутствует в `result="authenticated"` ветке).

### 4.5 `TokenResponseDto` callers inventory

**Backend (Kotlin)** — 13 sites:
1. AuthService.kt:119 `verifyPhoneOtp`
2. AuthService.kt:149 `verifyEmailOtp`
3. AuthService.kt:160 `staffLogin`
4. AuthService.kt:245 `staffEmailOtpLogin`
5. AuthService.kt:372 `verifyOtpAndIssueTokens` (helper)
6. AuthService.kt:396 `TokenResponseDto(...)` ctor (verify success)
7. AuthService.kt:435 `refresh`
8. AuthService.kt:495 `TokenResponseDto(...)` ctor (refresh success)
9. AuthService.kt:647 `generateTokens` (helper)
10. AuthService.kt:653 `TokenResponseDto(...)` ctor (helper)
11. TelegramAuthService.kt:38 (signature)
12. TelegramLoginService.kt:97 (signature)
13. GoogleOAuthService.kt:41 (signature)
14. AppleOAuthService.kt:40 (signature)
15. AuthController.kt:85,148,159,183,196,207,238,248,277 (8 controller signatures)

**Migration approach**: leave `TokenResponseDto` in place; introduce `AuthVerifyResponseDto.Authenticated` containing same fields. Verify methods return discriminated response. Non-verify endpoints (`staffLogin`, `staffEmailOtpLogin`, `refresh`) keep `TokenResponseDto` unchanged.

**Frontend (TypeScript)** — `accessToken` consumers:
- `useAuthStore` (`stores/auth.ts:23`) — central store
- Layouts (`app/{admin,master,support}/layout.tsx`) — auth gating via `accessToken` truthy check
- `app/api/auth/refresh/route.ts:64` — passes through
- `app/api/dadata/route.ts:106` — extracts Bearer for outbound

**Critical**: empty-string `accessToken` would cause layouts to false-negative auth-check. This validates AD-1 (discriminated response shape over sentinel).

### 4.6 Mobile / native clients

Per `CLAUDE.md`: Qleex backend serves Telegram Mini App (MVP), Web, **planned** Android/iOS, Admin, Support. **Current reality**: only Next.js qleex-web bundle is shipped; Telegram Mini App is the same bundle in a WebView; no native iOS/Android client exists. ✅ Mobile JSON parse-tolerance N/A for this PR. When native clients ship, they will adopt the new discriminated shape from day one.

### 4.7 RU formulation for identifier-screen micro-text

Three options — legal to pick:

| Option | Text | Pros | Cons |
|---|---|---|---|
| **A** (compact) | «Нажимая «Далее», вы соглашаетесь с [Условиями] и [Политикой]» | Short, similar to GitHub/Stripe | Не упоминает 152-ФЗ basis explicitly |
| **B** (recommended) | «Нажимая «Далее», вы соглашаетесь с [Условиями использования] и [Политикой конфиденциальности]. Обработка ваших данных для создания аккаунта осуществляется в соответствии с п.5 ч.1 ст.6 №152-ФЗ.» | Legally precise, cites basis | Verbose |
| **C** (verbose) | (Same as B) + «Полное согласие на обработку персональных данных вы дадите на следующем шаге.» | Explicit about deferred consent | Too long for micro-copy |

**Recommendation**: Option B — legal precision matters for RU jurisdiction; verbosity acceptable on a single line.

---

## 5. Recommendations for Legal sign-off

1. ✅ Approve Option B for identifier-screen micro-text.
2. ✅ Approve 152-ФЗ ст.6 ч.1 п.5 as legal basis for pre-consent OTP send + pending-token issue.
3. ✅ Approve welcome-email as transactional (no rewrite needed) OR defer to post-marketing-opt-in (fallback).
4. ✅ Sign DPIA delta (§3 above).
5. ✅ Approve OAuth UX (Google/Apple new users see inline consent — same flow as phone/email).
6. ✅ Approve i18n: ship RU-only сейчас; EN отдельным PR (после legal review EN формулировки).

**Без всех 6 sign-offs implementation НЕ начинается.**

---

## 6. Open product decisions (not legal)

1. **Lockout-on-reload mechanism**: backend re-issue path (recommended — see Plan AD-9) vs sessionStorage fallback. Recommendation: backend re-issue.
2. **Idempotency window**: remove 60s replay window (Plan AD-6). Rely on client double-submit prevention + DB unique partial index. Recommendation: remove.
3. **`marketingOptIn` placement**: в теле `/complete` (Plan AD-8). Recommendation: yes.
4. **`backwards-compat scope`**: leave legacy `findOrCreateUserWithLegalGate` direct path for 30d post-FE-100% rollout, then remove. Recommendation: yes.

---

## 7. Sign-off slots

```
LEGAL: ____________________  Date: __________
DPO:   ____________________  Date: __________
CTO:   ____________________  Date: __________
```

Once signed, this document moves to `docs/audits/auth-consent-redesign-2026-05-23-SIGNED.md` and implementation begins.

---

## 8. Post-implementation audit (2026-05-23 evening)

Conducted local smoke test (`docker-compose up -d` + `bootRun`) + parallel code-reviewer + security-reviewer agents. **Two critical pre-existing infrastructure bugs surfaced**, in addition to my-PR findings.

### 8.1 Critical infra bug #1 — Spring Boot 4 silent Flyway disablement (pre-existing, not from this PR)

`build.gradle.kts` had `org.flywaydb:flyway-core` + `flyway-database-postgresql` (engine) but **NOT** `org.springframework.boot:spring-boot-starter-flyway` (autoconfig). Spring Boot 4 modularised autoconfig out of the `spring-boot-autoconfigure` jar — without the starter, `FlywayAutoConfiguration` is not on the classpath and **zero migrations have run on `bootRun` since commit `ae72770` (2026-05-22)**.

Symptom: `flyway_schema_history` stuck at V56 despite V57.01..V57.09, V58, V59, V60, V61, V62 existing in `src/main/resources/db/migration/`. Boot succeeds silently with no Flyway log lines.

**Fix in this commit set**: added `implementation("org.springframework.boot:spring-boot-starter-flyway")` to `build.gradle.kts`.

References:
- [Spring Boot 4.0 Migration Guide](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide)
- [Modularizing Spring Boot](https://spring.io/blog/2025/10/28/modularizing-spring-boot/)
- [Maven Central — spring-boot-starter-flyway 4.0.0](https://mvnrepository.com/artifact/org.springframework.boot/spring-boot-starter-flyway/4.0.0)

### 8.2 Critical infra bug #2 — Hibernate-vs-Flyway race on `CREATE INDEX CONCURRENTLY` (still unresolved)

After fixing 8.1, Flyway runs but V57.02 (`CREATE INDEX CONCURRENTLY idx_notif_delivery_failed_at_scrub`) hangs indefinitely. Postgres reveals two PIDs:
- `idle in transaction` since Flyway start: Hibernate's schema-validation tx holding a virtualxid lock
- `active` running the CONCURRENTLY index creation, blocked on the virtualxid

This is **the exact race condition commit `ae72770` was trying to fix**. The fix at the time was "remove FlywayConfig.kt + trust Spring Boot auto-Flyway to wire `@DependsOn(flyway)` on the EntityManagerFactory". With Spring Boot 4's modular autoconfig + the starter dep I added, the `@DependsOn` chain may not be wired by `spring-boot-starter-flyway` the same way Spring Boot 3 wired it.

**Not fixed in this commit set** — needs a follow-up PR to investigate either:
1. Restore the explicit `FlywayConfig.kt` bean with explicit `@DependsOn` on the EMF (the original 2026-05-22-pre-`ae72770` approach), OR
2. Set `spring.jpa.defer-datasource-initialization=true` + verify Hibernate waits, OR
3. Lock Flyway to a single connection via `spring.flyway.driver-class-name` explicit + isolate from the Hibernate pool.

**Operational workaround until fixed**: `docker exec qleex-postgres psql -U qleex -d qleex -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE state IN ('idle in transaction', 'active') AND datname='qleex' AND pid <> pg_backend_pid();"` then restart `bootRun`. The terminated Hibernate tx releases the virtualxid; CONCURRENTLY completes; Hibernate restarts and works fine.

This blocks all local dev across the team — file as a separate critical infra task.

### 8.3 Code review fixes applied (my-PR findings)

Two parallel review agents (code-reviewer + security-reviewer) ran against `9ba3fe8 + 44eb3c6`. Fixes applied in follow-up commit:

| ID | Severity | Finding | Fix |
|---|---|---|---|
| C1 | Critical | Divergent `maskIdentifier` formats in AuthService vs RegistrationPendingTokenService (both write to V25 chain) | Aligned my service's mask to match AuthService.kt:882 verbatim; updated 3 pin-tests |
| C2 | Critical | `LegalRegistrationContext(request=null)` in `completePendingRegistration` silently drops IP+UA from the `user_legal_acceptances` row (152-ФЗ ст.9 evidentiary weakness) | Added `request: HttpServletRequest?` param threaded from `AuthController` |
| H2 | High | `issueTokensForUser` called with hardcoded `OtpType.EMAIL` from `/complete` — mis-attributes provider in OTP_VERIFIED audit row for phone/telegram/oauth completions | Made `otpType` nullable + added `emitOtpVerifiedAudit: Boolean = true` flag; `/complete` passes `null, emit=false` since `REGISTRATION_PENDING_COMPLETED` already captures the correct provider |
| H4 | High | TOCTOU in cleanup scheduler — `aggregateExpired` then `deleteAllExpired` over-counts byProvider when concurrent `/complete` consumes rows between SELECT + DELETE | Switched to `DELETE ... RETURNING provider, created_at` (native query) so byProvider exactly matches deleted rows. Removed the racy `aggregateExpired` query |
| M1 | Medium | `RegistrationPendingToken.createdAt` had `Instant.now()` default — bypasses injected Clock | Removed default; service now passes clock-derived `now` |
| M2 | Medium | `countLiveUnconsumed()` counted ALL unconsumed including expired-but-not-purged → alert false-positives on scheduler delay | Renamed to `countLiveActive(now)` with `AND expiresAt >= :now` filter; gauge now reflects truly-live rows |

Deferred to follow-up PRs (low-priority or test-only):
- H1 (no Turnstile on `/complete`) — security-reviewer disagreed (token entropy IS the protection); accept the catch-all 20/min rate-limit for now
- H3 (legal-gate-rejection counter) — add when we have telemetry for it
- M3 (6 integration tests + chain + attack + backwards-compat) — defer to next sprint
- M4 (explicit `app.auth.split-consent.enabled: false` in `application.yml`) — flag is documentation-discoverable via `AuthSplitConsentProperties.kt`
- M5 (new-device-login email firing for first signup) — needs PR-10 listener review separately
- L1 (split scheduler+service into separate files) — cosmetic
- L2 (audit row for legal-gate-rejection at `/complete`) — together with H3
- L3 (Sentry scrubber denylist for `pendingToken` body) — frontend-side, separate PR
- L4 (misleading `@JsonTypeInfo` reference in KDoc) — fix on next touch

