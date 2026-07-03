# Qleex — Fully-Native Mobile Apps (KMP core + SwiftUI/Compose UIs) — v2

> Four fully-native apps — client & master × iOS & Android — sharing a Kotlin
> Multiplatform (KMP) core with **100% native UIs** (SwiftUI + Jetpack Compose).
> Grounded against real Qleex backend code (2026-07-03) and hardened by a
> Staff-Eng plan-review (§K). **v2** folds in: the review fixes, the 2026 RF
> distribution reality, the verified repo facts (§J), and the user's launch
> decisions (§0).

## 0. Locked decisions (user, 2026-07-03)

1. **Stack** — KMP shared core + **native UIs** (SwiftUI + Compose). Not RN, not CMP.
2. **Scope** — build all **4 apps** (client/master × iOS/Android).
3. **Team** — full team, **aggressive** parallelism acceptable.
4. **Distribution (v2)** — **iOS = dev-only** for now (simulator / dev-device); iOS
   *store publication + TestFlight is deferred* until a sanctions-viable Apple entity
   exists. **Android leads** via **RuStore + AppGallery** (Play = best-effort free).
   "Сначала приложения — потом юридическая часть."
5. **Money (v2)** — **no active payments at launch. "С деньгами не работаем."** All
   money/membership surfaces are **built but hidden behind `app.payments.enabled`
   (default OFF)** — "делаем всё, но пока скрытое." Launch config = payments OFF ⇒ the
   booking funnel ends at confirmation with **no charge**; no IAP-classification battle
   on first store review.

## 1. Current reality — code-grounded facts (verified 2026-07-03)

**Backend stack:** Kotlin 2.1.10 (JVM target 23, JDK 25), Spring Boot 4.0.6, Gradle 9.3.1,
PostgreSQL 18 + PostGIS 3.6; 1331 Kotlin files / 43 packages / 350+ RBAC endpoints.
Money = **kopecks / Long** end-to-end; DTOs convert руб↔коп at the boundary; all responses
in `ApiResponse<T>`.

**Flyway max = `V68`** (`V68__master_city_requests.sql`) → new mobile migrations begin at **V69+**.

**Auth is already rich** (all under `/api/v1/auth/**`, permitAll):
phone OTP `POST /phone/{request,verify}` · email OTP `/email/{request,verify}` ·
**magic-link SHIPPED** `/email/magic-link/{request,verify}` (`com.qleex.auth.magiclink`) ·
Telegram `/telegram` + `/telegram/intent` · OAuth `/google` `/apple` ·
**WebAuthn/passkeys** `/register/{options,verify}` + step-up reauth · identity-linking
`/api/v1/app/me/identities/connect/{google,apple,telegram}` · refresh rotation `/refresh`.
`AuthProvider = {PHONE, EMAIL, TELEGRAM, GOOGLE, APPLE}`.

**Mobile P0 DONE** (2026-06-01) — `GET /api/v1/public/config` →
`PublicConfigDto { featureFlags, killSwitches, minSupportedAppVersion{soft,hard}×{ios,android} }`,
`Cache-Control: max-age=60`. The force-update backbone + kill-switches already exist.

**Push = multi-transport abstraction that already anticipates native** (`com.qleex.notifications.push`):
`interface PushTransport { send(endpoint,payload,ttl); supports(platform) }` ·
`PushPlatform{WEB,IOS,ANDROID}` · `PushProvider{WEB_PUSH,APNS,FCM}` ·
`PushEndpoint{user,platform,provider,endpoint:String,p256dh?,authSecret?,deviceLabel?,status}`
(`endpoint` holds a device token for native; WebPush fields nullable) ·
`PushController @/api/v1/app/push {register,unregister,endpoints,vapid-key}` ·
`PushDeliveryOrchestrator` (platform→transport) · `PushEndpointExpiryScheduler` ·
`max-endpoints-per-user:10`. Only `WebPushTransport` (VAPID) implemented today.

**OpenAPI codegen proven:** `docs/openapi.json` → qleex-web `api-generated.ts`. **CI artifact
is authoritative** (local regen not byte-reproducible — JDK25/springdoc ordering).

## 2. 2026 RF distribution/telemetry reality (research-backed — drives the plan)

- **iOS store access for a RF legal entity is effectively blocked** — Apple refuses RF-bank
  payment, restricts sanctioned-region enrollment, killed the Enterprise Program (Feb 2026),
  and was fined for RF dealings [macrumors, heise, appleinsider, developer.apple.com]. ⇒
  **iOS dev-only until a foreign entity exists** (§0.4). Even TestFlight needs a paid account.
- **Google Play** suspended seller services/payouts for RF-bank developers (Dec 2024); **free
  apps still install** [support.google.com, meduza]. ⇒ **RuStore + AppGallery primary**, Play
  best-effort-free.
- **FCM is geopolitically unreliable in RF** (RF has blocked Firebase IPs) [groups.google.com].
  ⇒ **RuStore Universal Push primary on Android; FCM best-effort; HMS for AppGallery.** RuStore
  push works **without Google Play Services** (critical for de-Googled RF devices) [rustore.ru].
- **KMP is production-ready in 2026**; **Kotlin 2.2.20 added direct Swift export** (no Obj-C
  bridging) [kotlinlang.org, kmpship.app]. ⇒ shared-core targets **Kotlin 2.2.20+**, decoupled
  from the backend's 2.1.10.
- **IAP physical-service exemption holds** (offline-rendered service booking is non-IAP) but is
  per-SKU [developer.apple.com, dodopayments]. Moot at launch (payments OFF); revisit when the
  flag flips — gift-cards/memberships may be classed digital.
- **Telemetry stays in-region** — Firebase unreliable; use **AppMetrica (Yandex)** and/or
  **self-hosted Sentry** (sentry.io SaaS is Western). All PII in RU (152-ФЗ).

## 3. Target architecture — `qleex-mobile` monorepo

```
qleex-mobile/                     Kotlin 2.2.20+  (decoupled from backend)
├─ shared/                        KMP (commonMain / androidMain / iosMain)
│   ├─ api/       OpenAPI→Ktor client + DTOs (money = Long kopecks)
│   ├─ domain/    booking rules, slot math, money format, consent (152-ФЗ two-stage)
│   ├─ data/      repositories, cache (typed TTL/keying), config poller (fail-open)
│   ├─ auth/      token lifecycle (access 15m mem / refresh 30d rotation), secure store
│   └─ platform/  expect/actual: Keychain⇄Keystore, device info, push token
├─ iosApp/        SwiftUI — client + master targets (dev-only distribution for now)
├─ androidApp/    Compose — client + master flavors (RuStore/AppGallery-first)
└─ ci/            Fastlane + Gradle + RuStore/AppGallery publish lanes
```

**Shared-core rules**
- **Versioned + contract-gated** (review fix): semver on `shared`; binary-compatibility-validator;
  consumer-driven contract tests per app; a `shared` public-API change requires a version bump +
  an **all-4-apps CI build gate**. Freeze the surface at end of Phase 0.
- **Networking:** Ktor + kotlinx.serialization; DTOs mirror the authoritative spec; codegen in CI.
- **Money:** `Long` kopecks everywhere; single `Money` type formats руб (RU locale) — **assert
  parity with backend rounding** (prior money-rounding bugs exist).
- **Auth store:** `expect`/`actual` — iOS Keychain (`…ThisDeviceOnly`), Android Keystore-backed
  EncryptedSharedPreferences. Access token memory-only; refresh rotation matches backend.
- **Config/force-update:** shared poller of `/public/config` (respect max-age=60); **fail-open on
  fetch failure** (last-known-good; never brick the app); soft floor = dismissible banner, hard
  floor = blocking wall; polled **pre-auth**. Floors are **deploy-time** (verified §J-H6);
  runtime incident lever = kill-switches.
- **UI 100% native:** shared exposes state holders / use-cases; SwiftUI + Compose own every
  screen, nav, animation, a11y (VoiceOver/TalkBack, Dynamic Type), dark mode, RU/EN, reduced-motion.

## 4. Feature scope

### 4a. Client app — MVP (launch, payments OFF)
- **Auth:** phone/email OTP · **magic-link** (explicit-confirm, fragment token, staff-blocked —
  verified §J-H4) · Google/Apple OAuth (**Sign in with Apple mandatory on iOS** if any social
  login shown) · passkeys. **152-ФЗ two-stage consent** (`registration_pending` → consent UI).
- **Discovery:** catalog + map (PostGIS `ST_DWithin`), search/filter, city select, master profile.
- **Booking funnel:** service → slot → confirm. **No charge step** (payments flag OFF). Slots are
  **server-authoritative, never cached as bookable truth** (review fix); create is **idempotent**
  behind the DB `EXCLUDE gist`; optimistic UI reconciles 409.
- **My bookings:** list/detail, cancel, reschedule.
- **Notifications:** native push (booking confirmed/cancelled/reminder 24h+1h) + in-app inbox;
  explicit permission UX (iOS prompt, **Android 13+ `POST_NOTIFICATIONS`**).
- **Account:** profile, favorites, settings, privacy/consent center, **delete account** (`DELETE
  /api/v1/app/me` — verified §J-H5).
- **Hidden behind `app.payments.enabled`:** СБП/Mir-via-TBANK `MOBILE_SDK` flow, saved-card,
  gift-cards, memberships — built, dark, off at launch.

### 4b. Master app — MVP
- **Auth:** master-role sign-in (phone/email/magic-link/OAuth); staff still OTP/WebAuthn-only.
- **Calendar/schedule:** day/week agenda, working hours, recurring breaks, max-bookings/day cap,
  blocked days.
- **Booking mgmt:** confirm / cancel / complete / no-show; walk-in create (off-platform CRM).
- **Profile ops:** services (title/price руб), portfolio (≤20), schedule replace.
- **Notifications:** new-booking / client-cancel push.
- **Flagged post-MVP:** finance-lite, waitlist queue, calendar-sync.

## 5. Native platform concerns

**iOS (both apps)** — min **iOS 16**, Swift 6 / SwiftUI; Keychain; **APNs** push; **Universal
Links** (verified app-links); Sign in with Apple; dark mode; VoiceOver + Dynamic Type; RU/EN;
reduced-motion. **Distribution: dev-only now** (§0.4) → App Store later.

**Android (both apps)** — **minSdk 28 / targetSdk 35**, Compose; Keystore EncryptedSharedPreferences;
push = **RuStore Universal Push primary + FCM best-effort (+ HMS for AppGallery)**; App Links;
Material 3; TalkBack; RU/EN; predictive-back. **No hard GMS dependency** — must run/push on
de-Googled devices. **Distribution: RuStore + AppGallery** (+ Play free best-effort, + APK).

**Both** — typed cache TTL/keying/invalidation (catalog/profile cacheable; slots/bookings not);
optimistic UI + retry/backoff; centralized error mapping from `ApiResponse.error`; force-update
wall/banner; crash/perf via AppMetrica + self-hosted Sentry; **no PII to non-RF endpoints**.

## 6. Distribution & store compliance

- **Launch stores:** **RuStore + AppGallery** (Android). Play = free best-effort if account viable.
  **iOS store deferred** (§0.4).
- **No active payments at launch** ⇒ simplest possible store review; **IAP question deferred**
  until `app.payments.enabled` flips (then: per-SKU classification; gift-cards/memberships may be
  digital → keep web-completed or justify).
- **Mandatory in-app account deletion** — satisfied by `DELETE /me` (§J-H5); surface in both clients.
- Privacy labels / Play Data-safety generated from the **actual** SDK data map; age rating; 152-ФЗ.
- Kill-switch + force-update posture validated before first public release.

## 7. CI/CD & quality gates

- **Fastlane** (iOS build/dev-signing now; App Store lane later) + Gradle; **custom RuStore
  (Gradle publish plugin) + AppGallery Connect API** lanes.
- **OpenAPI drift → codegen in CI** off the authoritative artifact; fail build on drift.
- **Tests:** shared KMP 80%+; iOS XCTest/Swift Testing; Android JUnit + Compose UI; **Maestro E2E**
  (login→catalog→book→push) on **GMS-present AND GMS-absent** Android profiles + iOS sim.
- **Static/security:** detekt/ktlint + SwiftLint; secrets scan; SBOM; push-secret vaulting.

## 8. Phasing (aggressive, full team; iOS dev-only, Android-first)

- **Phase 0 — Foundations:** `qleex-mobile` repo; `shared` skeleton (Kotlin 2.2.20+); **codegen
  spike** off CI spec; secure-store expect/actual; config poller (fail-open); CI + Fastlane +
  RuStore/AppGallery lanes; **backend prereqs §12**. Thin vertical: **login on all 4 apps**.
  Freeze + version the `shared` API.
- **Phase 1 — Client MVP × Android(ship) + iOS(dev):** discovery → booking → my-bookings →
  **native push** (RuStore primary; APNs on iOS dev builds). RuStore/AppGallery closed track.
- **Phase 2 — Master MVP × Android + iOS(dev):** calendar/schedule + booking mgmt + master push.
  (Parallel to Phase-1 hardening.)
- **Phase 3 — Polish + Android public + iOS-ready:** a11y/perf/force-update/kill-switch drills;
  RuStore + AppGallery public canary. iOS built & TestFlight-ready **pending the entity decision**;
  payments/memberships stay dark until money go-live (separate track).

**Parallelization:** shared-core team unblocks all four; per-platform pairs consume shared
use-cases; backend push/deep-link work streams alongside Phase 0-1.

## 9. Risks

- **iOS store entity** — deferred by decision (§0.4); revisit before any iOS public release.
- **Shared-core SPOF** — mitigated by semver + contract gate + all-4 build gate.
- **FCM RF unreliability** — mitigated by RuStore-push primary; measure delivery early.
- **De-Googled devices** — no hard GMS; GMS-absent E2E lane required.
- **OpenAPI non-reproducible regen** — always take the CI artifact.
- **KMP iOS interop** (coroutines/Flow→Swift async) — Phase-0 spike; Kotlin 2.2.20 Swift-export helps.
- **Money go-live** (separate future track) — reintroduces IAP classification; not a launch risk.

## 10. Acceptance / success metrics

- **Functional:** login (all methods) → catalog+map → book → my-bookings on Android + iOS(dev);
  master calendar/booking-mgmt; in-app delete present.
- **Reliability:** config-fetch failure never blocks open (fail-open verified); booking idempotent;
  409 reconciled without double-book; ghost endpoints pruned by expiry scheduler.
- **Security:** push secrets in Lockbox; app-links verified (SHA-256/AASA); magic-link
  explicit-confirm + staff-blocked preserved; no PII off-RF; access token memory-only.
- **Performance:** slot-endpoint p99 under mobile fan-out within budget; cold-start/FMP targets.
- **Observability:** per-transport push delivery + config-poll + booking-409 + crash-free dashboards
  before public canary.
- **Operational:** force-update bump runbook (deploy-time); store-outage runbook; kill-switch drill.
- **Testing:** shared 80%+; Maestro green on GMS-present **and** GMS-absent; money-parity tests.
- **Rollback:** every release remotely flag-gated; canary via `minSupportedAppVersion` + kill-switches.

## 11. (folded into §12 + §J — checklist retired)

## 12. Phase-0 backend — task breakdown (additive, flag-gated, V69+, TDD 80%+)

> Grounded in verified §J facts. Several classic prereqs are **already done** — noted inline.

1. **`V69__push_native_providers.sql`** — relax `push_endpoints_provider_check` to add
   `'RUSTORE'` (+`'HMS'`). **APNS/FCM already in the CHECK; `platform` CHECK already has
   IOS/ANDROID** (§J-H3) → this is the *only* schema change push needs. Additive + reversible.
   Test: `FlywayMigrationIntegrationTest` + insert a RUSTORE endpoint row.
2. **Extend native push registration** — `PushEndpointService.register` + `RegisterPushEndpointDto`
   currently hardcode `WEB/WEB_PUSH` (verified `PushEndpointService.kt:30,47-48`). Add explicit
   `platform` + `provider` to the register path (native: `endpoint`=device token, `keys`=null);
   keep the WEB path byte-for-byte. `PushProvider` enum += `RUSTORE`(+`HMS`). Dedup via existing
   `findByUserIdAndPlatformAndEndpoint`. Tests: register IOS/APNS + ANDROID/RUSTORE; WEB unchanged;
   reject invalid platform×provider combos; respect `max-endpoints-per-user:10`.
3. **Native `PushTransport` beans** (`com.qleex.notifications.push.transport`):
   - `ApnsPushTransport` `supports(IOS)` — APNs HTTP/2, token (.p8) auth.
   - `FcmPushTransport` `supports(ANDROID)` — FCM HTTP v1 (SA), **best-effort in RF**.
   - `RuStorePushTransport` `supports(ANDROID)` — RuStore Universal Push API, **no GMS needed**.
   - Each behind its own flag (default OFF); all secrets in **Yandex Lockbox**;
     `PushDeliveryOrchestrator` already routes platform→transport (add provider preference:
     RUSTORE before FCM on Android). Tests: transport selection, failure classification, retry.
4. **AASA + assetlinks** — add `apple-app-site-association` + `assetlinks.json` under the existing
   nginx `location ^~ /.well-known/` (verified `qleex.conf.hardened`, §J-H7). Serve as
   `application/json`, no redirect, on client + master hosts. Values: `TeamID.bundleID` (AASA),
   package + signing SHA-256 (assetlinks). Verifies Universal Links / App Links.
5. **Account-deletion surface** — **backend already done** (`DELETE /api/v1/app/me` +
   `AccountDeletionService` + 30-day grace + finalizer, §J-H5). No backend work; native UI + a
   confirm-state check only.
6. **Config poll** — **backend already done** (`/public/config`, P0). No backend work; the
   client-side fail-open contract lives in `shared`.
7. **OpenAPI/codegen in CI** — ensure the CI publishes the authoritative spec artifact for the KMP
   codegen step; no app-code change. Pick the generator (openapi-generator `kotlin` + Ktor) in the
   Phase-0 codegen spike.
8. **(Deferred — money track, NOT launch)** СБП/Mir-via-**TBANK** `MOBILE_SDK` flow: the payments
   schema already models it (`payment_reconfirmation_intents.provider_flow_type … MOBILE_SDK`,
   `PaymentProvider={STUB,TBANK}`, §J-H2). Wire only when `app.payments.enabled` go-live is scoped.

## J. Verified repo facts (2026-07-03 — replaces the old "to verify" checklist)

- **H2 payments:** `PaymentProvider={STUB,TBANK}`; СБП/Mir Pay via **TBANK acquiring**;
  `provider_flow_type` CHECK already includes `MOBILE_SDK`. (Deferred — no money at launch.)
- **H3 push CHECK/register:** `push_endpoints` `platform CHECK{WEB,IOS,ANDROID}`,
  `provider CHECK{WEB_PUSH,APNS,FCM}` → **only RUSTORE/HMS need V69**. Register path is WEB-hardcoded
  (`PushEndpointService.kt:30,47-48`) → DTO+service extension confirmed necessary.
- **H4 magic-link:** MASTER allowed; **staff hard-blocked** (`AuthService:315` →
  `MAGIC_LINK_STAFF_BLOCKED`); `MagicLinkFeatureFlag` = CLIENT/MASTER-only. Safe for master app.
- **H5 account delete:** `DELETE /api/v1/app/me` (`WhoamiController:66`) + `AccountDeletionService`
  + 30-day grace + finalizer + 152-ФЗ export. Store requirement satisfied.
- **H6 min-version:** `ClientConfigProperties.app.client-config.minAppVersion.{soft,hard}.{ios,android}`;
  **deploy-time by design** (kill-switches are the runtime lever). Client must fail-open.
- **H7 well-known:** nginx `location ^~ /.well-known/` already present (`qleex.conf.hardened`) →
  drop in AASA + assetlinks.

## K. Plan-review verdict (Staff-Eng, 2026-07-03) — folded in

Needs-refinement → **addressed**: iOS-entity blocker became decision §0.4; shared-core
contract/semver gate (§3); fail-open force-update (§3, §J-H6); server-authoritative non-cached
slots + idempotent booking (§4a); Kotlin 2.2.20+ decoupled (§2/§3); in-region telemetry (§2/§5);
per-SKU IAP deferred with payments (§0.5/§6). **Top-3 guardrails:** (1) no iOS store/CI commitment
until a viable entity — iOS dev-only, Android-first; (2) foreign push/telemetry optional & fail-open,
secrets in Lockbox, PII in RU; (3) `shared` versioned + contract-gated across all four, booking
server-authoritative + idempotent, force-update fails open.
