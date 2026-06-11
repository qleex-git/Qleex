# Qleex fix batch: routing 404s, photos, address-queue UI, name rule, numeric inputs + full-code audit fixes

## Context

User-reported issues across qleex.com (client) / master.qleex.com (LK) / admin.qleex.com, plus a request to review the last 20 commits in both repos and run a full-code bug audit (FE+BE) to top-company quality. Deliverable: fix everything below.

Repos: BE `/Users/kirill/Documents/projects/Qleex` (Kotlin, Spring Boot 4, `com.qleex`), FE `/Users/kirill/Documents/projects/qleex-web` (Next.js 16). Both push direct to `master` (pre-authorized). Execution order: **1 → 2 → 3 → 4 → 5 → 6 → audit fixes (§8)**.

**User decisions:** strict 404 for ALL cross-host paths (no convenience redirects); display-name rule = hard validation FE+BE; photo symptom = upload fails in master LK.

---

## 1. Routing: cross-context paths → 404 + repair broken admin nav (FE, critical)

**Root causes (confirmed at HEAD):**
- `src/lib/routes.ts` `denyRules` do cross-host 302s: `CLIENT:338` + `ADMIN:438` send `/portfolio` to master; `ADMIN:433` sends `/bookings` to client.
- **`ADMIN_POLICY.rewrites` (405-428) is missing `/bookings`, `/portfolio`, `/staff`, `/access-review`** although `src/app/admin/{bookings,portfolio,staff,access-review}` pages exist and AdminSidebar/AdminBottomNav link to them → admin nav is broken today (deny→client or fallback→/dashboard).

**Changes — `src/lib/routes.ts`:**
- `DenyRule` (line 57) → discriminated union: `{match, action?: 'redirect', target, stripPrefix?} | {match, action: 'reject'}`. Add `'deny-reject'` to `RULE_IDS` (35-49; the test coverage assertion re-derives from it).
- `decideDebug` deny branch (~861): reject arm returns `{kind:'reject', status:404, reason:'cross-context'}`, `ruleId:'deny-reject'`.
- **ADMIN rewrites**: add `'/bookings':'/admin/bookings'`, `'/portfolio':'/admin/portfolio'`, `'/staff':'/admin/staff'`, `'/access-review':'/admin/access-review'` (`/payments`,`/payouts` stay omitted — Offline Settlement gate). Delete the now-shadowed deny rules for `/bookings` + `/portfolio` (admin serves its OWN pages — this satisfies "no cross-host dump"; the host owns these paths).
- **All remaining cross-host denyRules in CLIENT (332-341), MASTER (379-388), ADMIN (429-440) → `action:'reject'`** — including prefix `/master`/`/admin` on client, `/masters`/`/salons`/`/help-center` on master, everything left on admin. No PWA manifest pins `qleex.com/dashboard` (verified) — no exceptions. (Grep for any manifest/start_url before landing as a final guard.)
- Same-host rewrites, canonical redirects, rootRedirect, www-redirect untouched.
- **Load-bearing link fix in same commit:** `/master/about` cross-links `/help-center` relying on the deny redirect → change to absolute `https://qleex.com/help-center`; grep master LK for other links relying on deny redirects (`/masters`, `/salons`).

**`src/middleware.ts`:** no functional change — `applyDecision` reject case (303-305) already serves the branded inline 404 (copy fits: "ошиблись в названии поддомена"); keep strict 'unknown' headers for rejects (static no-script page; one code path). Verify `emitUnknownHostEvent` doesn't fire for `deny-reject` (it keys on unknown-host ruleIds — already correct).

**Tests (`src/lib/__tests__/routes.test.ts`, update matrix FIRST per TDD):**
- Client `/services|/schedule|/portfolio|/salon|/clients|/dashboard` + prefix `/master/*|/admin/*` rows → `{ruleId:'deny-reject', kind:'reject', status:404}` (e.g. lines ~331, 334-338, 405-407).
- Admin `/bookings`→rewrite `/admin/bookings`, `/portfolio`→rewrite, add `/staff`+`/access-review` rewrite rows + canonical rows (`/admin/bookings`→301 `/bookings`); rest of admin denies → 404. Master `/masters|/salons|/help-center|/admin` rows → 404.
- Add `'deny-reject'` to the `hitRules` coverage set (~524).

**Verify:** vitest routes suite; `curl -sI https://qleex.com/portfolio` → 404 no Location; `curl -sI https://admin.qleex.com/bookings` → admin page (auth chain); click through admin sidebar on `admin.localhost:3000`.

## 2. Photos: two confirmed FE-config root causes + avatar cropping

**(a) Upload fails in master LK — ROOT CAUSE: CSP.** Prod `connect-src` (`src/middleware.ts` `buildCsp` ~158) lacks `https://storage.yandexcloud.net`; the presigned browser PUT (`src/lib/upload-api.ts:60`) is governed by connect-src → blocked. Bucket CORS is fine (tfstate: `qleex-prod-media`, public-read, PUT + all 5 origins). **Fix:** add `https://storage.yandexcloud.net` to connect-src (comment: presigned media PUT). **Verify:** devtools shows CSP violation pre-fix; upload succeeds post-fix.

**(b) Display — ROOT CAUSE: bucket-name mismatch.** Real buckets are `qleex-prod-media` / `qleex-staging-media` (terraform `qleex-${env}-${purpose}`), but `next.config.ts:38-47` remotePatterns allow `qleex-media` / `qleex-media-staging` → next/image 400s every storage photo. **Fix:** correct both patterns (keep `cdn.qleex.com`; keep path-scoped, no host wildcard). **Pre-check:** confirm `S3_PUBLIC_URL` in prod `.env.prod`/Lockbox = `https://storage.yandexcloud.net/qleex-prod-media` (path-style); if it's some other shape, align env instead. **Verify:** `/_next/image?url=<encoded photo url>&w=384&q=75` → 200; master LK portfolio + client profile render.

**(c) Moderation gating follow-up:** public DTO filters only REJECTED, default APPROVED, but `ImageProcessingHandler` can flip to PENDING — after display works, grep FE for any `=== 'APPROVED'` filter and check PENDING handling (small dedicated commit only if real).

**(d) Avatar cropping:** new dep `react-easy-crop` (~8KB gzip). Create `src/components/ui/ImageCropDialog.tsx` (existing Dialog; aspect 1, round for `shape='circle'`, zoom 1–3) + `src/lib/image-crop.ts` (`getCroppedBlob` via canvas.toBlob, q0.92). Modify `src/components/ui/AvatarUpload.tsx` `handleFile`: validate → object URL → crop dialog → cropped File → existing `useUpload`/`uploadImageToS3` presigned flow → `onUploaded(publicUrl)`. Portfolio `ImageUpload` intentionally NOT changed (don't force square). Tests: crop helper (canvas mock), dialog (stub react-easy-crop), AvatarUpload flow (select opens dialog; cancel uploads nothing). Risk: PNG re-encode can exceed 5MB → `useUpload` re-validates with friendly error (optional: transcode large PNG→JPEG).

## 3. Admin UI for address-verification queue + LK status (FE; BE shipped)

BE live: `GET /api/v1/admin/masters/addresses?status=NEEDS_VERIFICATION&page=&size=` + `PATCH /api/v1/admin/masters/{masterId}/address/verify` (`APPROVE`/`REJECT`/`SNAP`, reason 5–500, SNAP needs lat/lng) behind `PERM_MODERATE_PORTFOLIO`. The existing `admin/location-quality` page targets the older scoring endpoint — keep separate.

**New page `src/app/admin/master-addresses/page.tsx`** (mirror `admin/portfolio/page.tsx`: `useFilterParams`, `useQuery ['admin','master-addresses',page,status]`, `QueryErrorCard`, `canModeratePortfolio` gate):
- Row: displayName, city, address, shortAddress/landmark, geoSource/precisionLevel badges, updatedAt, has-coords indicator.
- Actions: APPROVE → existing `ReasonDialog` (already enforces ≥5 chars); REJECT → ReasonDialog destructive (note in UI: row stays in queue, reason goes to audit); SNAP → Dialog hosting `LocationPicker` (`context='admin_address_verify'` — extend `LocationContext` union in `src/lib/location/analytics.ts`; initial = row address/coords) + reason textarea; submit disabled until reason ≥5 and coords present.
- Mutations: invalidate query, toast; `handleStaffError` on error. Portfolio-style pagination.

**Wiring:** `src/lib/admin-api.ts` — `listMasterAddresses`, `verifyMasterAddress`; types — prefer `npm run gen:schema && npm run gen:api` regen (needs running BE), else hand-written `AdminMasterAddress`/`VerifyAddressBody` in `src/types/admin.ts` (established fallback); `ADMIN_POLICY.rewrites` `'/master-addresses':'/admin/master-addresses'` + matrix rows; `AdminSidebar` + `AdminBottomNav` entries (MapPin, «Адреса», permission MODERATE_PORTFOLIO).

**Master LK:** extend `MasterProfile` type (`src/types/api.ts` ~114) with `addressVerification?`; in profile-page Адрес field (244-276) show server-truth notice when `NEEDS_VERIFICATION`: «Адрес на проверке — мы сверим его вручную…» (keep existing unsaved-form hint).

**Tests:** page test mirroring portfolio queue tests (rows render, APPROVE/REJECT call API with right body, SNAP disabled-until-valid, permission-denied, error state); routes matrix rows. Manual: free-text address → appears in queue → APPROVE → badge clears; audit row visible.

## 4. Display name must contain registration name (BE first, TDD)

**BE (`MasterProfileService.kt` + `MasterProfileServiceTest.kt`):** private `validateDisplayNameContainsRegistrationName(user, displayName)` — `user.name` trimmed/blank→skip; case-insensitive `contains`; else `BusinessRuleException("Имя профиля должно содержать ваше имя из регистрации: «$name»")`. Call in `createProfile` (after `validatePolishFields`, ~136) and in `updateProfile` (~201) **only when displayName actually changes** — protects legacy-violating rows whose full-snapshot saves (e.g. FE switchType mutation) would otherwise brick. Tests: reject on create; case-insensitive accept; null/blank name skip; trimmed match; reject changed name on update; **allow unchanged legacy violating name on update** (regression guard).

**FE:** extract zod schema into `src/app/master/profile/schema.ts` `buildProfileSchema(registrationName?)` with `superRefine` containment on `displayName` (same message); `useMemo` schema on `user?.name` in page; `Field` hint «Должно содержать ваше имя: «N»». Onboarding `saveProfileStep`: same pre-submit check + toast (prefill from `user.name` already exists). Tests: `schema.test.ts` (pass/fail/case/null/trim/message).

Known semantics (accepted): nameless registrations skip the rule; renaming the account leaves old profiles valid until displayName is edited.

## 5. Digits-only numeric inputs (FE)

`digitsOnly` prop on `FormInput` (`src/components/master/MasterForm.tsx:54-71`) — not a new component (all call sites already use FormInput; keeps `valueAsNumber` + NaN-transform unions intact): `onKeyDown` blocks single printable non-digits (kills e/E/+/-/./,; allows ctrl/meta combos), `onPaste` strips non-digits via native value setter + dispatched `input` event (RHF-compatible), forces `inputMode='numeric' pattern='[0-9]*'`.

Apply at 7 call sites: profile `cancellationWindowHours`/`minAdvanceMinutes`/`maxAdvanceDays`/`workingSince` (~457-503), services price/duration + variant price/duration (`services/page.tsx` ~171/177/423/427 — all whole-₽/min integers, so blocking decimals is correct).

Tests (`MasterForm.test.tsx`): typing e/+/-/. blocked, digits pass; paste `12a3`→`123`; paste `abc`→empty; ctrl/cmd combos pass; RHF integration smoke — empty submit still resolves `undefined` through the NaN-union schema.

## 6. Categories — verification checklist (no code expected)

Confirmed at HEAD: 15 consumer files all import from `src/lib/categories.tsx`; **BE `ServiceCategory` enum == FE `SERVICE_CATEGORY_VALUES` — exact 12-value parity verified (names + order: HAIRCUTS…TATTOO, OTHER)**. Remaining quick checks at implementation time: (1) grep stray hardcoded labels outside categories.tsx/master-specializations.ts/generated types; (2) `LEGACY_CATEGORY_ALIASES` + `parseCategoryParam` wired into catalog URL parsing; (3) run `CategoriesSection.test.tsx`. Drift → separate `fix(categories)` commit; else zero code, record check in nearest commit message.

## 7. FE↔BE address contract notes (verified during exploration)

`GeoSource` parity OK (FE maps DADATA/GEOCODER_REVERSE→GEOCODER; BE enum MANUAL/BROWSER/GEOCODER/IMPORT). `a3394eaa` preserves geoSource on partial updates. Audit workflow re-checks remaining send paths (salon, profile/addresses, onboarding).

## 7b. Minor confirmed issues from design recon (fold into nearest commits)

- **AdminSidebar has no entry for `/location-quality`** — page exists + rewrite exists but is unreachable from nav. Add sidebar entry (fold into §3 commit).
- **FE `ModerationStatus` type (`src/types/admin.ts:19-20`) lacks `PENDING`** — BE has PENDING (ImageProcessingHandler re-review flow); admin portfolio UI can't represent/filter it. Extend type + portfolio page badge/filter (small task in §2c follow-up).
- **`cancellationWindowHours` zod (profile schema line 54) has no NaN-union** unlike its two siblings — clearing the field yields a confusing error. Align with the NaN-transform union (fold into §5 commit).
- Implementation cautions from recon: `workingSince` uses `setValueAs` (not `valueAsNumber`) — digitsOnly must not break it; services `VariantsSection` inputs are controlled string-state (digitsOnly path differs); rewrite rule fires BEFORE deny in `decideDebug`, so new admin rewrites shadow the deleted deny rules by order; before 404ing client `/services|/schedule|/salon|/clients`, grep both repos (sitemap, BE email templates, `CrossDomainLink` usages) for links to those client-host paths.

## 8. Audit findings — address-verification feature (PARTIAL: workflow stalled at 1/20 finders)

The 20-finder workflow died at the earlier session limit after only its address-contract finder returned. Those 8 findings (all on the new Phase-1 address-verification BE, commits `5455daa4`/`a3394eaa`) are recorded below. **The other 19 finders (auth, bookings, masters, platform, FE sweeps, commit reviews) never ran — full audit must be re-launched.**

**HIGH — fix with §3/address work:**
- **`AdminMasterModerationService.kt:102` — SNAP forces `precisionLevel=EXACT`, publicly unmasking private (INDIVIDUAL/GENERALIZED) masters' home addresses.** Fix: derive precision like `applyGeoFields` (EXACT only for salon owner/members; else GENERALIZED) or preserve existing precision. Never let admin SNAP downgrade privacy.
- **`MasterProfileService.kt:478` — Admin APPROVE is not sticky: any later profile save re-derives and re-flags the approved address back to `NEEDS_VERIFICATION`.** Fix: re-derive only when geo inputs actually changed this save (compare address/lat/lng/geoSource/precision before applying DTO), or persist an admin override (`verifiedByAdminAt`).

**MEDIUM:**
- **`MasterProfileService.kt:442` — preserved geoSource lets an address-text change keep VERIFIED (moderation bypass via direct API).** Fix: preserve `profile.geoSource` only when `dto.address == stored address`; if address text changed without explicit `dto.geoSource`, fall back to MANUAL → re-queue.
- **`docs/openapi.json` not regenerated** for new admin endpoints + `addressVerification` field → BE CI drift gate fails, FE types stale. Fix: regen `docs/openapi.json` from running BE, then `npm run gen:schema && gen:api` in qleex-web. (Ties into §3 typing.)
- **`AdminMasterQueryService.kt:33` — verification queue paginates with no ORDER BY** → unstable page boundaries after V8 backfill floods it. Fix: `Sort.by(DESC,"updatedAt").and(Sort.by("id"))` (rides the V8 partial index).

**LOW:**
- `V8__master_address_verification.sql:37` — backfill predicate diverges from runtime derivation (whitespace addresses; NULL address + MANUAL coords). Use `btrim(address)<>''`, drop `address IS NOT NULL` guard.
- `AdminMasterModerationService.kt:72` — SNAP rewrites public address but doesn't evict `master-profile-slug` cache (unlike other public-content mutators). Add to `@CacheEvict` (and `moderatePortfolioPhoto` shares the gap).
- `AdminMasterQueryService.kt:31` — queue lists inactive/deactivated profiles. Use `findAllByAddressVerificationAndIsActiveTrue`.

*(§8 to be completed after re-running the full audit workflow — task #8.)*

---

## Verification (end-to-end)

- FE per commit: `npm run test`, `npm run lint`, `npx tsc --noEmit`; routes suite gates §1.
- BE: `./gradlew test` (min `MasterProfileServiceTest`); email-content tests before any image build (deploy discipline).
- Prod probes after deploy: curl 404s (§1), CSP-clean upload + photo render (§2), admin queue flow (§3).

## Commit breakdown (conventional commits, direct to master)

**Qleex:** 1) `feat(masters): require display name to contain registration name`; 2+) audit-finding fixes per module.
**qleex-web (ordered):** 1) `fix(routing): reject cross-context paths with 404 + add missing admin rewrites` 2) `fix(media): allow presigned PUT in CSP + correct storage remotePatterns` 3) `feat(master): validate display name contains registration name` (after/with BE) 4) `feat(ui): digits-only mode for numeric form inputs` 5) `feat(admin): master address verification queue` (+ LK status notice, may split) 6) `feat(ui): avatar crop dialog (react-easy-crop)` 7+) audit fixes / conditional `fix(categories)`.

## Decisions log

1. Routing: strict 404 everywhere cross-context (user); admin `/bookings`+`/portfolio` serve admin's OWN pages via new rewrites (they exist; nav links to them) — consistent with "no cross-host dump".
2. Name rule: hard FE+BE validation, containment, case-insensitive, skip when registration name unset (user).
3. Photos: CSP connect-src + remotePatterns fixes (root causes found); symptom was upload failure (user).
4. Cropping: react-easy-crop, avatars only (portfolio not forced square).

---

# Приложение A — детальный дизайн (из design-агента)

## A1. Routing (§1) — точные изменения

`DenyRule` → discriminated union (reject-правило не несёт бессмысленный target):
```ts
export type DenyRule =
  | { match: {type: MatchType; value: string}; action?: 'redirect'; target: ...; stripPrefix?: string }
  | { match: {type: MatchType; value: string}; action: 'reject' }
```
- `RULE_IDS` += `'deny-reject'` (тест пересобирает покрытие из этого списка — матрица обязана получить кейсы).
- `decideDebug` deny-ветка (~861): reject-арм → `{kind:'reject', status:404, reason:'cross-context'}`, ruleId `'deny-reject'`.
- ВАЖНО: rewrite (Rule 6) срабатывает РАНЬШЕ deny (Rule 8) — новые admin-rewrites затеняют удаляемые deny на те же пути.
- `buildCanonicalPath` 301-ит только пути, присутствующие в rewrites — поэтому /admin/bookings сейчас падает в fallback (вторая половина бага).
- `emitUnknownHostEvent` ключуется на unknown-host ruleIds — deny-reject туда не попадает (и не должен).
- AdminSidebar линкует short-paths через toCtxPath (src/lib/urls.ts:288-296); AdminBottomNav — канонические /admin/*. После фикса прокликать ОБА меню.
- PWA: манифеста со start_url=qleex.com/dashboard нет (проверено) → /dashboard на клиенте тоже 404 (строгий вариант по решению пользователя). Матрица: строка 405 (?source=pwa) перепиcывается на deny-reject.

## A2. Имя профиля (§4) — точные изменения

BE `MasterProfileService.kt`:
```kotlin
private fun validateDisplayNameContainsRegistrationName(user: User, displayName: String) {
    val registrationName = user.name?.trim()?.takeIf { it.isNotEmpty() } ?: return
    if (!displayName.contains(registrationName, ignoreCase = true)) {
        throw BusinessRuleException("Имя профиля должно содержать ваше имя из регистрации: «$registrationName»")
    }
}
```
- createProfile: после validatePolishFields (~136). updateProfile (~201): ТОЛЬКО если dto.displayName != profile.displayName — иначе switchType-мутация (full-replace со старым displayName, profile page 140-179) бракует legacy-профили.
- Тест-конвенции: JUnit5 + MockitoExtension(LENIENT) + mockito-kotlin, фикстуры MasterTestFixtures, helper testUser(), имена в бэктиках.
- 6 тестов: reject-на-create; case-insensitive accept; null/blank skip; trim; reject изменённого на update; allow НЕизменённого legacy (регрессия switchType).

FE: вынести схему в `src/app/master/profile/schema.ts` → `buildProfileSchema(registrationName?)` c superRefine; `useMemo` по user?.name; hint в Field («Должно содержать ваше имя: «N»» — Field прячет hint при ошибке, MasterForm.tsx:46-47). Onboarding saveProfileStep: та же проверка + toast перед сабмитом.

## A3. Кроп аватара (§2d)

- Новые файлы: `src/components/ui/ImageCropDialog.tsx` (props: src|null, aspect=1, round, onConfirm(areaPixels), onCancel), `src/lib/image-crop.ts` (`getCroppedBlob(src, areaPixels, mime)` через canvas.toBlob q0.92).
- AvatarUpload.handleFile (37-65): validate → URL.createObjectURL → диалог → getCroppedBlob → new File → существующий useUpload (re-validate + presigned PUT) → onUploaded(publicUrl). Отмена → revokeObjectURL + сброс input.
- Грепнуть всех потребителей `<AvatarUpload` — кроп достанется им автоматически (убедиться что ок).
- Риск: PNG после canvas-реэнкода может превысить 5 МБ → useUpload повторно валидирует (дружелюбная ошибка); опционально транскод больших PNG→JPEG.

## A4. digitsOnly (§5)

```tsx
// FormInput: digitsOnly prop
onKeyDown: e.key.length===1 && !/[0-9]/.test(e.key) && !e.ctrl/metaKey → preventDefault
onPaste: чистая цифровая вставка → native path; иначе preventDefault + digits через нативный value-setter + dispatchEvent('input') (RHF-совместимо)
+ inputMode='numeric' pattern='[0-9]*'
```
- 7 call-sites: profile cancellationWindowHours/minAdvanceMinutes/maxAdvanceDays (valueAsNumber)/workingSince (setValueAs — НЕ ломать!), services price/duration (data-testid master-services-price-input/-duration-input), VariantsSection 423/427 (controlled string-state — другой путь обновления, проверить отдельно).
- Заодно: cancellationWindowHours zod → NaN-union как у соседей (сейчас plain z.number()).
- Тесты: блокировка e/+/-/., paste 12a3→123, paste abc→пусто, ctrl/cmd проходят, RHF-smoke пустого сабмита через NaN-union.

## A5. Admin-очередь адресов (§3)

- BE (отгружено): GET /admin/masters/addresses (status default NEEDS_VERIFICATION, page/size cap 100, БЕЗ total) + PATCH .../address/verify; AdminMasterModerationService.verifyAddress:71-114: APPROVE→VERIFIED; REJECT→ОСТАЁТСЯ NEEDS_VERIFICATION (в UI пометить «останется в очереди, причина в аудит»); SNAP: lat/lng обяз. (-90..90/-180..180), ставит GEOCODER+EXACT+VERIFIED, опц. перезапись address/shortAddress; reason trim ≥5; аудит VERIFY_MASTER_ADDRESS; CacheEvict masters-list+master-profile.
- ⚠️ Аудит-находка (HIGH, на верификации): SNAP принудительно ставит precisionLevel=EXACT — для приватных мастеров (GENERALIZED) это раскрывает точный адрес. При имплементации FE: SNAP-диалог должен предупреждать; BE-фикс — сохранить прежний precisionLevel для INDIVIDUAL без салона (войдёт в §8).
- Эталоны: страница admin/portfolio/page.tsx (useFilterParams + enumCodec/numberCodec, ReasonDialog (сам энфорсит ≥5), QueryErrorCard, PageHeader, canModeratePortfolio), тест admin/portfolio/__tests__/page.test.tsx.
- LocationPicker: props 30-44; LocationContext union (src/lib/location/analytics.ts:10-23) += 'admin_address_verify'; проверить наличие shortAddress в Location-типе (нужен для SNAP).
- Типы: api-generated.ts НЕ содержит AdminMasterAddressDto → предпочесть npm run gen:schema && gen:api (нужен живой BE), иначе ручные типы в src/types/admin.ts (конвенция «regen will subsume»).
- RETURN_TO_POLICY.admin=['/dashboard'] — returnTo на новую страницу не сохранится (как у всех admin-страниц, ок).

# Приложение B — слепые зоны (докопать при имплементации)

- AdminMasterQueryService.listAddressesForVerification — сортировка/isActive/N+1.
- testUser() — выставляет ли name; маппинг BusinessRuleException→HTTP (404/409/400?) в GlobalExceptionHandler.
- Онбординг-визард идёт ли через createProfile (контроллер /app/masters).
- handle-mutation-error.ts — как FE показывает 400/409 с русским message.
- Другие писатели displayName на BE (греп `displayName =`).
- Внешние ссылки на client /services|/schedule|/salon|/clients (sitemap, BE email-шаблоны, CrossDomainLink) — греп ПЕРЕД 404.
- Тесты middleware-уровня — существуют ли.
- ImageProcessingHandler — когда флипает фото в PENDING; кто передаёт filterRejected=true.
- Реальный S3_PUBLIC_URL на проде (env/Lockbox) — сверить до фикса remotePatterns.
- fetch-openapi.mjs — нужен ли живой бэкенд для регена типов.

# Приложение C — риски

1. 404 клиентских /services|/schedule|/salon|/clients ломает старые внешние ссылки (принято пользователем: строгий вариант).
2. Admin /bookings и /portfolio — НЕ 404, а собственные admin-страницы (rewrites): буквальное «404» сломало бы сайдбар. Согласовано.
3. /staff + /access-review rewrites — расширение скоупа коммита §1 (улучшение, было fallback→/dashboard).
4. Безымянные регистрации (user.name=null) пропускают правило имени; переименование аккаунта оставляет старые профили валидными до правки displayName.
5. digitsOnly блокирует десятичные — все 7 полей целочисленные (₽/мин/часы/дни/год), ок.
6. PNG-кроп >5МБ — дружелюбная ошибка, опц. транскод.
7. OpenAPI-реген требует живого BE — fallback ручные типы.
8. REJECT не выводит строку из очереди — продуктовый бэклог (отдельный статус REJECTED на BE).

# Статус аудита (§8)

Воркфлоу wf_217c7139-a27 (20 файндеров: 8 коммит-ревьюеров × 40 коммитов, 4 целевых охотника, 8 модульных свипов; верификация 3-голосами для CRITICAL/HIGH) — РАБОТАЕТ. Подтверждённые находки будут дописаны в §8 этого файла по завершении. Уже видна 1 сырая находка (HIGH, ждёт верификации): admin-SNAP → precisionLevel=EXACT раскрывает адрес приватных мастеров.

# Трекинг задач (снапшот 2026-06-11 ~01:4x)

1. [ ] Routing: cross-context 404 + admin rewrites (/bookings /portfolio /staff /access-review) + help-center absolute link + матрица тестов — qleex-web, commit `fix(routing)`
2. [ ] Media: CSP connect-src += storage.yandexcloud.net; remotePatterns → qleex-prod-media / qleex-staging-media — qleex-web, commit `fix(media)`
3. [ ] BE: displayName содержит имя регистрации (create + update-on-change, BusinessRuleException, 6 тестов TDD) — Qleex, commit `feat(masters)`
4. [ ] FE: buildProfileSchema(registrationName) + hint + onboarding check + тесты — qleex-web, commit `feat(master)`
5. [ ] digitsOnly: FormInput prop + 7 call-sites + cancellationWindowHours NaN-union + тесты — qleex-web, commit `feat(ui)`
6. [ ] Admin-очередь адресов: /admin/master-addresses (APPROVE/REJECT/SNAP+LocationPicker) + admin-api + типы + rewrite + sidebar/bottomnav (+location-quality пункт) + LK-бейдж «адрес на проверке» — qleex-web, commits `feat(admin)`+`feat(master)`
7. [ ] Кроп аватара: react-easy-crop + ImageCropDialog + image-crop helper + AvatarUpload — qleex-web, commit `feat(ui)`
8. [ ] §8: дождаться wf_217c7139-a27, дописать подтверждённые находки сюда, реализовать фиксы (вкл. SNAP precisionLevel=EXACT privacy, если подтвердится)

Порядок: 1 → 2 → 3 → 4 → 5 → 6 → 7 → 8. Каждый FE-коммит: npm run test + lint + tsc --noEmit. BE: ./gradlew test.

---

# PROGRESS SNAPSHOT — 2026-06-11 ~11:15

## Shipped (qleex-web @ origin/master)
- `ad1eeb3` fix(routing): reject cross-context paths 404 + admin rewrites (item 1)
- `bed096d` fix(media): LK photo upload CSP + storage remotePatterns (item 2a/b — FE side)
- `b8649e4` fix(routing): master sidebar rewrites (team-chat, fns-partner) + 404 test coverage

## Verified
- Cross-context isolation: 0 leaks (exhaustive page×host sweep).
- Master+admin nav: 0 broken entries except by-design Offline-gated payments/payouts + dead /signup.
- qleex.com/portfolio → 404; admin/bookings + admin/portfolio → admin's own pages (leak fixed).

## Audit findings (background workflow wf_a19d1cfc-9cf)
Full snapshot: `docs/plans/audit-findings-snapshot-2026-06-11.md` (95 findings: 5 CRIT / 13 HIGH / 28 MED / 49 LOW — RAW Find-phase, verification was still running).

### Must-action highlights (cross-checked, real):
- **CRIT (BE) — companion to my item-2 photo fix:** `@ValidPublicUrl` hardcodes `/qleex-media/` and `S3_PUBLIC_URL` doc points at non-existent bucket; real bucket is `qleex-prod-media`. The FE fix (bed096d) is necessary but NOT sufficient — BE attach endpoint 400s the real storage URL. FIX BE validator + confirm prod S3_PUBLIC_URL.
- **CRIT (FE) — full-replace clobber:** saving schedule-page buffer wipes address/pin/socials/geo via FULL-REPLACE updateProfile. (Relates to item 3/4 + clobber-guard family.)
- **HIGH (routing, mine):** admin console "Открыть" → bare `/users/{id}` 404s on admin host (ADMIN rewrite `/users` is exact-match; `/users/123` falls through). Needs prefix-aware rewrite or absolute link.
- **HIGH (BE):** booking email/SMS CTA deep-link points at outbox-event id, not booking id (broken link in every booking email).
- **HIGH (BE):** REVIEW_REQUESTS opt-out → DB CHECK violation 500.
- **HIGH (BE):** public slot list ignores minAdvanceMinutes (shown slots rejected at booking).
- **HIGH (BE):** precisionLevel not preserved on partial updates (sister of a3394eaa) + admin APPROVE reverted on next save (matches §8 earlier).
- **HIGH (FE):** cancellationWindowHours NaN blocks save (already in item 5 plan); rebook empty sheet; portfolio lightbox wrong photo; registration-pending recovery dead code (reads data.error.code vs data.errorCode) ×2.
- **HIGH (BE security):** staff passkey enrollment needs no step-up (session-hijack → persistent attacker passkey).

## Remaining plan items
- #3 displayName contains registration name (BE+FE, TDD) — NOT STARTED
- #4 (was merged into #3 numbering) — see canonical items
- #5 digitsOnly numeric inputs (+ cancellationWindowHours NaN fix from audit)
- #6 admin address-verification queue UI + LK badge
- #7 avatar crop dialog
- #8 triage full audit findings → fix CRIT/HIGH (verification-confirmed only)

---

# PROGRESS SNAPSHOT 2 — 2026-06-11 ~16:20 (post-audit fixes)

## Shipped since snapshot 1 (all pushed to master)
qleex-web:
- f563cef feat(master): FE display-name contains registration name + cancellationWindowHours NaN fix
- ffc9327 fix(master): schedule buffer uses targeted endpoint (no profile wipe)
Qleex:
- 3b5569bb fix(media): @ValidPublicUrl accepts Object Storage URLs (CRIT — photo attach 400)
- efb4937a feat(masters): BE display-name contains registration name
- cbc4e644 docs(audit): confirmed findings + env bucket fix
- 53b38805 fix(masters): targeted /me/buffer endpoint (CRIT — full-replace profile wipe)
- d391d13f fix(masters): durable admin address-approval + preserve opted-in precision (2 HIGH)
- 18688e28 fix(notifications): V9 allow REVIEW_REQUESTS opt-out (HIGH — was 500)

## DONE (both CRITICALs + these HIGHs)
- CRIT photo attach (BE validator) + CRIT buffer-clobber (targeted endpoint)
- HIGH admin APPROVE durability + precisionLevel preservation
- HIGH REVIEW_REQUESTS opt-out 500
- HIGH env.prod.example wrong bucket
- (plan items 1-4 done)

## REMAINING §8 HIGH (confirmed, not yet fixed)
- Qleex BookingEmailSmsNotificationHandler: booking email/SMS CTA deep-link points at outbox-event id, not booking id (broken link in every booking email)
- Qleex SlotEngine: public slot list ignores master.minAdvanceMinutes (shown slots rejected at booking)
- Qleex BookingLifecycleFinalizer: finalizer blind-overwrites concurrently-changed status (no @Version/status recheck)
- Qleex StaffMfaController: staff passkey enrollment requires no step-up (factor takeover)
- Qleex MasterProfileService:499 (MEDIUM): deriveAddressVerification trusts BROWSER/IMPORT coords
- qleex-web useAuthFlow.ts: registration-pending recovery dead code (reads data.error.code vs data.errorCode) — also MasterAuthPage.tsx
- qleex-web MasterProfilePage.tsx: rebook button opens empty booking sheet (service step never renders)
- qleex-web PortfolioStrip.tsx: lightbox always opens first photo regardless of tapped thumbnail
- qleex-web admin/staff/page.tsx: "Открыть" → bare /users/{id} 404s on admin host (routing — needs prefix rewrite or absolute link)

## REMAINING plan items
- #5 digitsOnly numeric inputs
- #6 admin address-verification queue UI + LK badge
- #7 avatar crop dialog (react-easy-crop)

Full confirmed list: docs/plans/audit-confirmed-2026-06-11.md (22 MED, 45 LOW also pending triage).

---

# PROGRESS SNAPSHOT 3 — 2026-06-11 ~16:55 (ALL §8 HIGHs done)

## §8 HIGHs — ALL FIXED (pushed)
qleex-web:
- 15db86c admin/staff "Открыть" 404 → /admin/users/{id}; useAuthFlow+MasterAuthPage dead recovery (extractErrorCode)
- 84df840 rebook opens correct service + portfolio lightbox opens tapped photo
Qleex:
- 767b8ab2 booking email/SMS CTA deep-links to booking id (not outbox event id)
- 978a9107 slot listings honour master.minAdvanceMinutes
- 7bed6563 lifecycle finalizer re-reads under lock + status guard (race/clobber)
- 65e2281c staff passkey enrollment requires step-up when already enrolled

## Cumulative this session — 2 CRITICAL + 8 HIGH + 1 MEDIUM (cancel-window) + plan items 1–4
All committed + pushed to master, both repos. Each with tests; suites green.

## STILL REMAINING
- Plan items: #5 digitsOnly numeric inputs · #6 admin address-verification queue UI + LK badge · #7 avatar crop dialog
- §8 MEDIUM (22) incl: deriveAddressVerification trusts BROWSER/IMPORT (MasterProfileService:499); V7 taxonomy silent remap (no audit); openapi.json regen; queue ORDER BY; + others in docs/plans/audit-confirmed-2026-06-11.md
- §8 LOW (45)

---

# PROGRESS SNAPSHOT 4 — 2026-06-11 ~17:15 (all plan items + CRIT/HIGH + first MEDIUMs done)

## Shipped since snapshot 3
qleex-web:
- 6fae036 feat(master): digits-only numeric inputs (#5)
- 79290fa feat(admin): master address-verification queue UI + LK badge (#6, + location-quality nav)
- a0f33f7 feat(ui): avatar crop dialog react-easy-crop (#7)
- (earlier) 15db86c, 84df840 — FE HIGHs
Qleex:
- 7729b93e fix(masters): address-queue ORDER BY + flag IMPORT-sourced addresses (2 MEDIUM)
- (earlier) booking-email, slot minAdvance, finalizer race, passkey step-up HIGHs + V9

## STATUS: COMPLETE for the requested scope
- Plan items #1–#7: ALL DONE.
- §8 audit: 2 CRITICAL + 8 HIGH + 3 MEDIUM (queue order, IMPORT trust, cancel-window NaN) fixed.
- Every change has tests; FE suites + targeted BE suites green; tsc/lint clean; all pushed to master.

## REMAINING (long tail — needs product judgment or low impact; not yet done)
MEDIUM (~19 left): FE ModerationStatus lacks PENDING (portfolio badge/label polish); V7 taxonomy silent remap had no audit log (one-shot, already ran); openapi.json regen (CI drift gate — needs running BE); BROWSER-geolocation trust (kept trusted by decision); + others in docs/plans/audit-confirmed-2026-06-11.md.
LOW (45): V8 backfill predicate drift, slug-cache evict on SNAP, cosmetic empty-states, etc.

Full list: docs/plans/audit-confirmed-2026-06-11.md.

---

# PROGRESS SNAPSHOT 5 — 2026-06-11 ~17:40 (MEDIUM sweep — all no-product-decision ones done)

## MEDIUM fixed this pass (pushed)
Qleex:
- 523a7a68 reorderServices full-set guard; review_count APPROVED-only; legacy category converter
- 7729b93e (earlier) address-queue ORDER BY; IMPORT-source flagged for review
qleex-web:
- 135be52 stale specialization param on category change; "Все рядом" coords; useOtpInput dedup; review-reply query key; refresh circuit-breaker transient
- c5c1888 email-setup captcha token; onboarding duplicate-service guard
- e699c7b admin users-page block/unblock step-up

Total MEDIUM fixed: 11 (+ 3 folded earlier: cancel-window NaN, MasterAuthPage recovery, addressVerification LK badge/admin UI via #6).

## MEDIUM deliberately DEFERRED (need a product / design decision — NOT bugs to fix blind)
- L95 Tax-visibility gate omits booking/any-master surfaces — payments product scope.
- L107 bufferMinutes not race-safe (DB GIST has no buffer) — needs decision: hard-guarantee (widen the persisted interval / EXCLUDE constraint, a migration) vs document as best-effort read-time. Either way a product/ops call.
- L131 Profile specialization picker offers all categories' tags — UX decision: scope chips to the master's own categories vs BE-reject cross-category tags.
- L203 SUPPORT /payouts + L209 /admin/payments|payouts short rewrites — entangled with the Offline-Settlement gate (payment routes are canonical-only BY DESIGN so the pre-decide gate catches them). Adding short rewrites risks bypassing that gate; needs the gate-aware design, not a blind rewrite.

## LOW (45) — untouched (hygiene/cosmetic; e.g. V8 backfill predicate drift, SNAP slug-cache evict, V7 remap audit-log).

---

# PROGRESS SNAPSHOT 6 — 2026-06-11 ~18:20 (FINAL — full suites green)

## Additional fixes since snapshot 5 (pushed)
qleex-web:
- 7584cc8 fix(routing): admin/support payment pages reachable when enabled, still gated when offline (master /payouts pattern: short rewrite + short form in PAYMENT_ROUTES_BY_CONTEXT). Proven by middleware tests in BOTH modes.
- d2719fa fix(admin,ui): admin PENDING-photo filter + ImageUpload GIF-hint
Qleex:
- 1aa51d0c fix(masters,bookings): SNAP evicts master-profile-slug cache + buffer documented best-effort
- (RateLimitFilter /actuator startsWith → exact/'/actuator/' boundary — in this commit set)

## FINAL VERIFICATION
- Full BE suite: BUILD SUCCESSFUL (./gradlew test).
- Full FE suite: 3442/3442 passed (384 files).
- Full FE lint: clean (--max-warnings=0). tsc: clean.

## COMPLETE
- Plan items #1–#7: done.
- §8 audit: 2 CRITICAL + 8 HIGH fixed; ALL no-product-decision MEDIUM fixed (incl. payment-route reachability done safely); several LOW fixed (queue ORDER BY, slug-evict, actuator boundary, PENDING filter, GIF hint, location-quality nav, /master-addresses page).

## Remaining = genuine product/design decisions OR low-value/risky hygiene (intentionally NOT auto-changed)
- L95 tax-visibility gate scope (payments product).
- L131 specialization picker scoping (UX decision: restrict to offered categories vs BE-reject).
- L107 buffer hard-guarantee (migration on the core anti-double-booking EXCLUDE constraint — ops/product call; documented as best-effort in code).
- LOW tail: staff-login timing oracle, session-revoke AT lifetime, midnight-spanning schedule check, PII-wipe address retention, V7/V8 migration audit (shipped/immutable), auth-resilience bootstrap edges, review-dialog pagination, INN-prompt dead link, etc. — each needs its own scoped decision or is cosmetic.

---

# PROGRESS SNAPSHOT 7 — 2026-06-11 ~18:40 (deferred decisions resolved per user)

User picked: L95 close gate (BE), L131 FE-scope picker, L107 keep best-effort.

- 2397e348 fix(bookings): close tax-visibility gate on createBooking + any-master
  (mirror catalog predicate; createBooking→NotFound, any-master filtered;
  catalogProperties injected as defaulted last param; flag off today → no behavior
  change; +any-master gate test).
- dd74059 fix(master): scope profile specialization chips to the master's offered
  categories (legacy out-of-scope tags stay removable; falls back to all when no
  services).
- L107: kept read-time best-effort (already documented in SlotAvailabilityService).

## FINAL STATE — every requested item closed
Plan #1–7 ✓ · 2 CRIT ✓ · 8 HIGH ✓ · ALL MEDIUM ✓ (incl. the 3 that needed a
decision) · safe LOW sweep ✓. Full BE suite green, FE 3442/3442, lint --max-warnings=0
clean, tsc clean. ~60 commits, both repos on master.

Remaining = only the low-value/cosmetic LOW tail (timing oracle, PII-retention,
midnight-spanning schedule, review-dialog pagination, INN dead-link, shipped/
immutable V7/V8 migration audit notes, auth-resilience bootstrap edges) — each a
scoped follow-up, none blocking.

---

# PROGRESS SNAPSHOT 8 — 2026-06-11 ~19:10 (self-review fold + clean LOW tail + plan re-verified)

## Shipped this pass
qleex-web:
- c615b524 (Qleex, earlier) fix(masters): code-review fixes — updateBufferMinutes
  @Transactional + @CacheEvict (real HIGH the self-review caught), createProfile/
  updateProfile slug-cache evict, buildProfileDto APPROVED-only review count.
- 7aacd49 (qleex-web) fix(web): harden save/whoami guards, avatar URL leak, SnapDialog remount
  - L461 profile/addresses: reject a coordinate-less save (toast + return) instead
    of defaulting to (0,0) — was poisoning the catalog DISTANCE origin.
  - L449 useAuthFlow (name + telegram) + MasterAuthPage: guard whoami/updateMe
    non-null casts — an empty 2xx envelope no longer commits an authenticated-but-
    userless shell (throw into catch / logout, mirrors AdminAuthPage.checkRole).
  - AvatarUpload: revoke blob: preview URL on unmount (object-URL leak).
  - MasterForm: digitsOnly paste falls back to direct assignment when the native
    value-setter descriptor is unavailable.
  - master-addresses SnapDialog: key-based remount seeded from props (no render-
    phase setState).
  - NearbySection: guard origin against non-finite / (0,0) coords.
  - L269 location/types: corrected the GeoSource/derived-state mirror comment —
    DegradedMode is FE-only, no backend counterpart.

## Plan re-verified against LIVE code (not just snapshots)
Confirmed present in the actual source on both repos:
- #1 deny-reject + all 5 admin rewrites (bookings/portfolio/staff/access-review/master-addresses)
- #2 CSP storage.yandexcloud.net + qleex-prod/staging-media remotePatterns + BE ValidPublicUrl bucket-config
- #3/#6 admin/master-addresses page + queue ORDER BY (updatedAt DESC, id ASC)
- #4 BE validateDisplayNameContainsRegistrationName + FE buildProfileSchema
- #5 digitsOnly on profile (4) + services (4) inputs
- #7 ImageCropDialog + react-easy-crop dep
- §8 HIGH: booking-email CTA→bookingId · slot minAdvance · finalizer lock+guard ·
  passkey step-up · admin «Открыть»→/admin/users/ · V9 migration · tax-gate createBooking

## FINAL VERIFICATION
- Full BE suite: BUILD SUCCESSFUL (./gradlew test).
- Full FE suite: 3442/3442 passed (384 files). lint --max-warnings=0 clean. tsc clean.
- Both repos pushed to master, working trees clean (only skip-bucket files left).

## REMAINING — cosmetic/low-risk LOW tail only (nothing blocking)
Login timing-oracle, address PII-retention, midnight-spanning slot check, review-
dialog pagination, INN dead-link, audit notes on already-deployed/immutable V7/V8
migrations, auth-bootstrap edge cases. Each is its own small scoped follow-up.

---

# PROGRESS SNAPSHOT 9 — 2026-06-11 ~21:45 (LOW-tail sweep — clean/no-decision ones done + reviewed)

## Shipped (both pushed)
Qleex e0cb4736 fix(masters,auth): close LOW audit tail
- L317 getPortfolioForMaster gates on the public-visibility predicate (isActive +
  user ACTIVE + tax-declaration) — deactivated/suspended/tax-hidden master's photos
  no longer browsable by id. +3 tests.
- L323 deletion finalizer wipes address/shortAddress/landmark/accessNotes/lat/lng/
  geoSource (precision→NONE) — closes the GDPR/152-ФЗ retention gap.
- L281 staff-login dummy BCrypt compare on unknown-email branch — removes the
  user-enumeration timing oracle.
- L257 master magic-link degrades to base template on variant render failure
  (mirrors OtpEmailService) — a render gap can't 500 sign-in.

qleex-web 33f2921 fix(web): close LOW audit tail
- L425 SUPPORT_POLICY rejects (404) foreign-context paths like ADMIN (was silent
  302→dashboard). +4 matrix rows + snapshot.
- L413 Rule 9 allow-list uses boundary-safe matchesPrefix (not raw startsWith).
- L269 corrected GeoSource superset/mirror comment.
- L341 normalizeGeoSource maps ADMIN_OVERRIDE→GEOCODER (was lossy→MANUAL) in
  profile + onboarding.
- L395 __resetRefreshDedup resets circuit-breaker globals (test isolation).

## Code review (java-reviewer + typescript-reviewer over the diffs)
0 CRITICAL / 0 HIGH. FE fully approved. BE: 1 MEDIUM (missing visibility-gate
tests → FIXED, +3 tests) + LOW FQN-imports (FIXED). The "requireNotNull no-op"
LOW was incorrect — Kotlin's `by lazy` inferred the platform return as nullable
and compilation FAILS without it → kept.

## Verification
Full BE suite BUILD SUCCESSFUL. Full FE suite 3446/3446 (384 files). tsc clean,
lint --max-warnings=0 clean.

## STILL REMAINING — genuine product/design decisions OR low-value/risky (intentionally not auto-changed)
- Immutable/shipped migrations: L227 V8 backfill predicate drift, L233 V7 remap
  audit-log (both already applied; baseline immutable → doc-only).
- Product/design: L263 portfolio auto-approve default (moderation policy), L353 INN
  dead-link (needs INN-verification UI that doesn't exist), L455 reviews-dialog
  pagination, L131 already done, L419 CLIENT_POLICY allowlist flip (risky; real
  client routes /reviews,/notifications,/help would need careful allowlisting),
  L431 staff fallback-redirect masks 404 (observability tradeoff), L443 openapi
  regen (needs running BE — ops).
- Narrow/low-value: L245 review-request at-least-once (design tradeoff), L287
  status-recheck centralize (no bug, refactor), L293 session-revoke AT lifetime
  (per-user vs per-session blocklist tradeoff), L305 abandoned-booking overlap
  probe, L311 midnight-spanning schedule check, L347 reorder-during-delete,
  L371/L377/L389 onboarding draft (sortOrder/coords/TTL), L383 deviceId
  first-subdomain (documented), L401 request-gate bootstrap race, L407 dark-consent
  tokens (cosmetic), L329/L335 email analytics tag hygiene.

---

# PROGRESS SNAPSHOT 10 — 2026-06-11 ~22:00 (narrow/low-value LOW tail — ALL done)

## Shipped (both pushed)
Qleex 604434cf fix(bookings,notifications,auth): clear narrow LOW audit tail
- L311 SlotAvailabilityService schedule-window check compares instants on the
  resolved date (not wall-clock LocalTime) — a midnight-spanning booking no
  longer passes.
- L305 abandoned-booking availability probe uses a true interval-overlap query
  (startsAt < end AND endsAt > start) — new countActiveBookingsForMasterOverlapping.
- L245 review-request marks handled BEFORE send (at-most-once) — removes the
  at-least-once duplicate-prompt hazard.
- L287 TokenIssuanceService backstops BLOCKED_STATUSES at the issuance chokepoint
  (defence-in-depth; inline checks kept).
- L293 SessionsService documents the accepted AT-expiry window on revoke.
- L329 shared templateFromEventType (new EmailTemplateNaming.kt) — EmailEngagement
  rows key on the template name, not raw eventType.
- L335 OTP + retry email sends carry the locale tag (metrics no longer bucket as
  unknown).

qleex-web 0d7112c fix(web): clear narrow LOW audit tail
- L377/L389 onboarding draft persists geocoded coords/geoSource + TTL discard
  (v4 bump); L371 photo sortOrder based on server portfolio count.
- L347 portfolio ignores reorder while a delete is in flight (no stale-id PUT).
- L401 axios rejects a tokenless authed request during bootstrap with a RETRYABLE
  error (not CanceledError) so React Query re-issues once the token lands.
- L407 dark-consent overrides --q-text-muted + --q-border-focus.
- L383 device-id documents the accepted one-time re-login migration edge.

## Tests
Two suites updated for the intended contract changes (AbandonedBooking → new
overlap method; ReviewRequest → mark-before-send). Both green.

## Verification
Full BE suite BUILD SUCCESSFUL. Full FE suite 3446/3446 (384 files). tsc + lint clean.

## REMAINING — only genuine product/design/ops decisions (NOT auto-changed)
- Immutable/shipped migrations: L227 V8 backfill predicate, L233 V7 remap audit-log.
- Product/design: L263 portfolio auto-approve default, L353 INN dead-link (needs
  INN-verification UI), L455 reviews-dialog pagination, L419 CLIENT_POLICY allowlist
  flip (risk to real client routes), L431 staff fallback-redirect masks 404, L443
  openapi regen (needs running BE — ops).
- Doc-only/won't-fix: L383 deviceId edge (documented), L293 AT window (documented).
Everything code-actionable without a product call is now CLOSED.

---

# PROGRESS SNAPSHOT 11 — 2026-06-11 ~22:55 (product items + openapi regen + V10 — ALL closed)

## Shipped (both pushed)
qleex-web:
- 7246b2d fix(web): INN CTA hidden (no verification UI), honest reviews-dialog label,
  CLIENT_POLICY rejects foreign short-paths (strict isolation), staff fallback documented.
- e421479 chore(api): regen openapi (src/openapi.json + api-generated.ts) — new admin
  address-verification endpoints + /me/buffer + non-null addressVerification field;
  +3 test fixtures gained the now-required field.
Qleex:
- 452d1f45 docs(masters): portfolio auto-approve documented as deliberate.
- 6d0bb850 fix(masters,docs): V10 reconcile address_verification + regen docs/openapi.json.

## How the two "hard" items were actually done (top-level, not deferred)
- **L443 openapi regen** — booted the BE locally (`local` profile, pg:5433), regenerated
  BOTH snapshots with each repo's own canonical tool (FE fetch-openapi.mjs; BE
  scripts/dump-openapi.sh — the one backend-ci's openapi-drift-check diffs against).
  Live-vs-committed diff was EXACTLY the intended additions (admin address endpoints +
  /me/buffer + addressVerification), zero phone/identity noise. Regen surfaced real
  fallout (generated MasterProfile now requires addressVerification) → fixed 3 fixtures.
  Cross-repo `1.0` vs `1` (Python json.dumps vs JS JSON.stringify) is a pre-existing
  emitter quirk; each file matches its OWN CI.
- **L227 V8 drift** — NOT an edit to the immutable V8; a forward V10 migration that
  recomputes address_verification == runtime deriveAddressVerification. Runs after
  V8/V9 pre-traffic, so durable admin-APPROVEs (geoChanged-guarded) survive. Idempotent.
  Validated by the full BE suite (Flyway applies it clean).
- **L233 V7 audit-log** — genuinely NOT retroactively fixable: V7 already remapped the
  rows and recorded nothing, so the old→new mapping is unrecoverable. Closed one-shot;
  operators audit current categories directly. No code change possible.

## Verification
Full BE suite BUILD SUCCESSFUL (V10 applies clean). Full FE suite 3453/3453. tsc + lint
clean. BE openapi-drift-check will pass (docs/openapi.json regenerated from live).

## AUDIT FULLY CLOSED
Every finding from audit-confirmed-2026-06-11.md (2 CRIT, 13 HIGH, 28 MED, 49 LOW) is now
either FIXED or has an explicit, justified resolution (documented tradeoff / closed
one-shot). Nothing code-actionable remains.
