# Changelog

All notable changes to the Qleex backend are documented in this file.

Format based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
versioning follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [1.7.0](https://github.com/qleex-git/Qleex/compare/v1.6.0...v1.7.0) (2026-09-25)


### Features

* **audit:** pivot to all events for a reference id (jsonb @&gt; + GIN index) ([42e0ca5](https://github.com/qleex-git/Qleex/commit/42e0ca596b40491ed861772ff7f079951ae49949))
* **audit:** read-time humanisation — descriptor titles + resolved reference names ([6b4ee04](https://github.com/qleex-git/Qleex/commit/6b4ee04568467b3a97b5a110adc02d58e372af8c))
* **audit:** universal reference resolution + more descriptor titles ([11af491](https://github.com/qleex-git/Qleex/commit/11af491a068361762c20055e29a30f0aa23a73f3))
* **auth:** a real server-side logout, and one session per device ([a0cd878](https://github.com/qleex-git/Qleex/commit/a0cd87882c96b53e1895814e65447eee30d32a6e))
* **citywaitlist:** client-side city demand waitlist (Phase 1 [#4](https://github.com/qleex-git/Qleex/issues/4) backend) ([7cf48f8](https://github.com/qleex-git/Qleex/commit/7cf48f88fdc243f9a0d608562a2961078aa43475))
* **client-export:** xlsx export with a visit-history sheet ([8b5123a](https://github.com/qleex-git/Qleex/commit/8b5123a36fdddcf6bcde587503d1acb9b0a0939d))
* **client-import:** 152-ФЗ attestation, vendor money-header aliases, 10k-row cap ([142b827](https://github.com/qleex-git/Qleex/commit/142b82748b9f47431ef8f279af67f616457a8b5d))
* **client-import:** full client card — ФИО, gender, discount, card, 2nd phone, tags ([1a157a4](https://github.com/qleex-git/Qleex/commit/1a157a45dedbcb8a0755513a8c3dc739217ab560))
* **client-import:** let the master untick rows, enforced server-side ([d0b2ff3](https://github.com/qleex-git/Qleex/commit/d0b2ff3dcd7f361fc1c736d20749aba5f02b87e8))
* **client-import:** manual column mapping, header-row detection, template download ([06ef7d1](https://github.com/qleex-git/Qleex/commit/06ef7d1b96e7fcc8744453aa98125d9f90b5a9a7))
* **client-import:** per-visit history mode + pg_trgm fuzzy duplicate hints ([1b7877a](https://github.com/qleex-git/Qleex/commit/1b7877a84ffd21ed164e2605f3d78b71d127d83f))
* **clients:** чёрный список — мастер блокирует клиента от онлайн-самозаписи (Feature 2 backend) ([e2015b1](https://github.com/qleex-git/Qleex/commit/e2015b1512fee560101e02175e5a9e59a9e9c00b))
* **email:** мастер после регистрации не получал письма вообще — добавлено приветствие ([6775f9a](https://github.com/qleex-git/Qleex/commit/6775f9a22fbb984066295b348559a70d66f2dedb))
* **growth:** реферальная программа, SEO-агрегаты, интервал перезаписи ([1b5c894](https://github.com/qleex-git/Qleex/commit/1b5c89476bc001e79f79b20b5394d95a313e0142))
* **legal:** сведения об операторе в публичном конфиге + V2 версий документов ([d66242d](https://github.com/qleex-git/Qleex/commit/d66242dea05a3ef72d9a0d11d0d90137fb3005b8))
* **master:** off-platform city waitlist («моего города нет в списке») ([45dd1d9](https://github.com/qleex-git/Qleex/commit/45dd1d95935ae87f945abc82a36f3049bef46e00))
* **masters:** «Документы» — сертификаты/дипломы на публичном профиле (Feature 3 backend) ([8aa9ca2](https://github.com/qleex-git/Qleex/commit/8aa9ca2c08cd9577224eacf5d1b12e7250468951))
* **masters:** block bookings for BLOCKED/REJECTED; accept выезд radius as location ([a651a22](https://github.com/qleex-git/Qleex/commit/a651a22dec74b7614906bf97d15e0423a7693a15))
* **masters:** district/metro catalog filter via landmark spatial EXISTS ([b23e03d](https://github.com/qleex-git/Qleex/commit/b23e03d1ed38ee3a5bc8cb27616264bc9af55e9b))
* **moderation:** consolidate master lifecycle — visibility gate, PAUSED, booking cascades ([d5206ae](https://github.com/qleex-git/Qleex/commit/d5206ae8b758c6e71ea14a3b499e434ef9f3d84e))
* **monitoring:** scrape node-exporter — сигнал свежести бэкапа наконец кто-то читает ([d79579c](https://github.com/qleex-git/Qleex/commit/d79579cc2fdfcb59d9b30f439e6f1786d2831b7b))
* **push:** accept native device tokens (iOS APNs, Android FCM/RuStore/HMS) ([8f6060b](https://github.com/qleex-git/Qleex/commit/8f6060b16007ad8621758e3b312d0d1a264fcaa7))
* **push:** APNs transport (iOS) — ES256 .p8 JWT over HTTP/2, gated OFF ([82b20ab](https://github.com/qleex-git/Qleex/commit/82b20abd45faae6224fc0a70c84d936eed34b428))
* **push:** badge count = unread notifications + chats (match client app total) ([323badf](https://github.com/qleex-git/Qleex/commit/323badff0f510aaa70062a48c7021f4fbb893882))
* **push:** FCM transport (Android) — OAuth2 service-account, HTTP v1, gated OFF ([c98b19d](https://github.com/qleex-git/Qleex/commit/c98b19d7eea1262e53c55486b226cb8839d2c703))
* **push:** HMS transport (Huawei/AppGallery) — OAuth2 client-credentials, gated OFF ([0872318](https://github.com/qleex-git/Qleex/commit/08723189c685390a8ffdc132c6cac19ba2d910f2))
* **push:** native push config seam (per-transport APNs/FCM/RuStore/HMS credentials) ([8812962](https://github.com/qleex-git/Qleex/commit/88129622a3fd19ef48d6356ecc788f0ed1daa71c))
* **push:** native-push credential health check + bounded response bodies ([d1bb32b](https://github.com/qleex-git/Qleex/commit/d1bb32b4c893b6f8c1dfecf8009bdf91263a1033))
* **push:** RuStore transport (Android/RF) — static service-token, gated OFF ([973cae7](https://github.com/qleex-git/Qleex/commit/973cae75d13ba530ea146a5acfb23a95599c2026))
* **push:** send recipient unread count in web-push payload for the app badge ([592ba1b](https://github.com/qleex-git/Qleex/commit/592ba1bdf4090c45ee1d9df8999aaef667add278))
* **salons:** expose per-master rating + reviewCount on public team DTO (Phase 1 [#6](https://github.com/qleex-git/Qleex/issues/6) backend) ([6f5d112](https://github.com/qleex-git/Qleex/commit/6f5d112bc1736447285946adceb6368cabb92f9b))
* **salons:** кабинеты/ресурсы как измерение брони — CRUD + защита от двойного бронирования ([ab36af4](https://github.com/qleex-git/Qleex/commit/ab36af49460901220b9629b3df45f43b3e078c96))
* **salons:** назначение ресурса на бронь — walk-in + переназначение из журнала (слайс 2) ([e7260d5](https://github.com/qleex-git/Qleex/commit/e7260d5b984167eb6f4f55183758f2e8b27c2b79))
* **salon:** цикличный/сменный график для салонных мастеров (V91) ([0ec3c50](https://github.com/qleex-git/Qleex/commit/0ec3c50988329fc9847aee1f95012efe3b30397b))
* **scheduling:** сетка слотов стала настройкой мастера, а не константой движка ([0fff852](https://github.com/qleex-git/Qleex/commit/0fff8529584958e0b352d98b41ab4a9b498d0651))
* **scheduling:** цикличный график — сущность, эндпоинт и паритет всех поверхностей (Feature 4, слайс 2) ([e4129ed](https://github.com/qleex-git/Qleex/commit/e4129ed006932ff0d2da2d6e439a4193a3948fcb))
* **scheduling:** цикличный/сменный график — ядро движка (Feature 4, слайс 1) ([f990a37](https://github.com/qleex-git/Qleex/commit/f990a3756547bb3503dd73c7cb60eaacaf81b43e))
* **uploads:** scanning port for direct uploads, legacy .xls, and stop spooling to a file ([3f68de8](https://github.com/qleex-git/Qleex/commit/3f68de856689cd3f64f4b2ec36b37e9e5f1aa702))


### Bug Fixes

* **api:** publish the real boolean field names in OpenAPI + close import commit tails ([35c0236](https://github.com/qleex-git/Qleex/commit/35c023669f0e2bebe0781d0d45c53d639ea7b294))
* **audit:** address review findings on H1 outbox + booking promo + earnings ([2415997](https://github.com/qleex-git/Qleex/commit/2415997ce186bf11dc9d4b4c9d575727b79f68bf))
* **audit:** inventory-lock retry, notification error visibility, earnings SUM + validation ([5b29d02](https://github.com/qleex-git/Qleex/commit/5b29d022aae7db0b9efde2af56fe554ae993ffe8))
* **audit:** remaining LOWs — staff fallback secret, captcha fail-fast, support rate-limit config ([6b91dcc](https://github.com/qleex-git/Qleex/commit/6b91dcc384199ae9f69dfacd8de1aa42feca796f))
* **audit:** route EARNINGS_EXPORT payload to metadata, not entityType ([b9293a2](https://github.com/qleex-git/Qleex/commit/b9293a2d547ceb0fa1da714ccfcbb85b1ff22702))
* **audit:** route send-path app/unsubscribe URLs through AppUrlProperties (M4) ([79aee43](https://github.com/qleex-git/Qleex/commit/79aee4315a888f5812ed6696e1bcc81bdcba0db7))
* **auth:** bound deviceId on every login path, not just refresh ([6041ece](https://github.com/qleex-git/Qleex/commit/6041ece38756d9efb993b0aaf3620bcbee0b8a81))
* **auth:** close the defects two review passes found in the session work ([483c3b0](https://github.com/qleex-git/Qleex/commit/483c3b0e7efac41a1dd44268eb7150e32f5834bb))
* **auth:** device binding is a detection signal, not a logout switch ([5b57a68](https://github.com/qleex-git/Qleex/commit/5b57a688f5ca281f137a75020132561dfae642b2))
* **auth:** stop signalling recoverable refresh failures as a dead session ([138a663](https://github.com/qleex-git/Qleex/commit/138a6637fdf3b3dda0f20795f503857306dd03ca))
* **auth:** нормализация email на входе API — @Email отвергал пробел от мобильной клавиатуры ([b2acb8e](https://github.com/qleex-git/Qleex/commit/b2acb8e72485aeab4e3020cdd2ee80784683e66b))
* **bookings:** deposit-fraction gift-card forfeit on late cancel (H2 granularity) ([84e7f47](https://github.com/qleex-git/Qleex/commit/84e7f475a5341598990dc43aeec2ca63076c172d))
* **bookings:** forfeit gift-card/package funding on late cancel + kill booking-list N+1 ([3bf0873](https://github.com/qleex-git/Qleex/commit/3bf087310054d22f233f212b11d921c28e7ce511))
* **bookings:** ресурс брони — эндпоинт как sibling assign-master (PUT /bookings/{id}/resource) ([07e903f](https://github.com/qleex-git/Qleex/commit/07e903fcc8cfda2ddb0719f55dafff423bd0102b))
* **booking:** подсказки переноса для салонной записи шли по календарю владельца ([5161e2c](https://github.com/qleex-git/Qleex/commit/5161e2cd6a74a505526f4b37ec1cd8ef6f2ba529))
* **booking:** раздельные календари салона — сотрудники больше не блокируют друг друга ([b242153](https://github.com/qleex-git/Qleex/commit/b2421532cfd52af7ce8590b588a5ed80988dec0b))
* **build:** give the test task a heap ceiling — the full suite was OOM, not red ([671d21f](https://github.com/qleex-git/Qleex/commit/671d21f6aaa89f27458278423df85ee1724039c3))
* **catalog:** drop vestigial OFFSET from master search flow (M5) ([58e00b9](https://github.com/qleex-git/Qleex/commit/58e00b97fdd1492aa970c804e9123c0a4f03bb7c))
* **catalog:** overflow-safe page offset in master catalog pagination ([e8551f6](https://github.com/qleex-git/Qleex/commit/e8551f63bcb4ebd013c0ea861473a4ebb64aa2ba))
* **catalog:** цикличный мастер выпадал из фильтра «свободно сегодня» ([645269e](https://github.com/qleex-git/Qleex/commit/645269e139c4718054838340bdc89bf285ed59e6))
* **ci:** APNs test bundle IDs com.qleex.app -&gt; com.qleex.ios ([bbd6414](https://github.com/qleex-git/Qleex/commit/bbd64149858ce409352c0a61ef55181f56c233a0))
* **ci:** the ktlint gate has been failing — make it green again ([e627b84](https://github.com/qleex-git/Qleex/commit/e627b841514fc0afc89f5a5f8bb443f0d626c6ea))
* **citywaitlist:** drop @Transactional so authed dedup-recovery survives the race ([914a3c2](https://github.com/qleex-git/Qleex/commit/914a3c28f208e8667f62347315565d6aba94bdc2))
* **citywaitlist:** group admin demand by LOWER(cityName) only, not (cityName, slug) ([385a4e4](https://github.com/qleex-git/Qleex/commit/385a4e4fefc253e9794dc2fb769adc00452bd33c))
* **citywaitlist:** tighten /public/city-waitlist rate-limit to 20/min (audit) ([2892518](https://github.com/qleex-git/Qleex/commit/2892518ac1528897d3ddef8719c58988334fd956))
* **client-export:** stream the xlsx workbook and scope the visit sheet to exported clients ([aa99aa4](https://github.com/qleex-git/Qleex/commit/aa99aa4de84fa6ea78c908392903be73168e1f66))
* **client-import:** 5 defects found reviewing Phase 1 (data loss, sniff regression, DoS) ([cd91122](https://github.com/qleex-git/Qleex/commit/cd91122ddcd84e8790e4ad2b2d96bd90af361a19))
* **client-import:** 7 defects from the Phase 2 review — 4 of them lost the whole batch ([24bed6d](https://github.com/qleex-git/Qleex/commit/24bed6d5e85623182fe946e0dd14a0349150cd61))
* **client-import:** 8 defects from the Phase 3 review, incl. double-counted spend ([d93a7dc](https://github.com/qleex-git/Qleex/commit/d93a7dcea768407abbe3fb6bac96669151a87f82))
* **client-import:** ImportOptions must carry its own defaults (Jackson 3 has no Kotlin module) ([41713a9](https://github.com/qleex-git/Qleex/commit/41713a972c933d8409907d0e1a28400874b82040))
* **client-import:** refuse an over-cap commit up front; stop mangling exported phones ([c02426b](https://github.com/qleex-git/Qleex/commit/c02426b0df4a0094f7ea471658a2b03cfe03230a))
* **client-merge:** слияние клиентов не перепривязывало retail_sales — продажи теряли клиента ([91c40bf](https://github.com/qleex-git/Qleex/commit/91c40bf8155fcd8ea90c31f479993be5a45aa97f))
* **db:** two migrations both claimed V77 — Flyway refused to boot ([73f7a3f](https://github.com/qleex-git/Qleex/commit/73f7a3f1b0fcaea480dfcf1f2b530de875cdcb01))
* **db:** доводки по полному DB-ревью перед деплоем (аудит блокировок, CHECK окна цикла, updated_at) ([d5c9f4f](https://github.com/qleex-git/Qleex/commit/d5c9f4fcbff8d259847f01fb06aba55f0a5949c5))
* **email:** сотрудникам и мастерам уходили КЛИЕНТСКИЕ шаблоны — аудитория не передавалась никем ([5e027f1](https://github.com/qleex-git/Qleex/commit/5e027f14478959a463ea958fe63300475d231a33))
* **health:** устаревшая гео-база больше не роняет весь health + учения по восстановлению ([68ef788](https://github.com/qleex-git/Qleex/commit/68ef78869a2e58efcfd66d9d7a2cbaaf580c466a))
* **jackson:** add the Jackson-3 Kotlin module and pin the historical JSON names ([096fa16](https://github.com/qleex-git/Qleex/commit/096fa16ace1feee28661180153ff6862dddfa6d2))
* **masters:** repair MasterControllerTest — two genuine defects, not stale assertions ([0952de9](https://github.com/qleex-git/Qleex/commit/0952de9f8e2010f49e163e00651f110a75b93221))
* **monitoring:** доставка алертов на почту + три правила, которые горели вхолостую ([43d494b](https://github.com/qleex-git/Qleex/commit/43d494b516d854514415d776479d5c05334f284b))
* **observability:** the metrics scrape was 401 — every alert rule was dead ([a291f9a](https://github.com/qleex-git/Qleex/commit/a291f9a9acaed7215a0ae58f5eb4437610140d63))
* **ops:** refresh-sypexgeo врал «backend is not running» и скрывал, что база не подхвачена ([c3005ed](https://github.com/qleex-git/Qleex/commit/c3005ed21acd165e6306d92758ba5586f8557dbb))
* **outbox:** make failure metrics commit-accurate + cover the rollback-recovery path ([7ef1373](https://github.com/qleex-git/Qleex/commit/7ef1373d54deb34d33fe670869b7aa3ce7b22494))
* **outbox:** two-phase claim so handler network I/O runs outside the lock (H1) ([d657881](https://github.com/qleex-git/Qleex/commit/d65788189bbe69f9f160f4a417c146b6f1da84ff))
* **push:** build VAPID keys via JDK EC crypto, not interaso string factory ([9438f70](https://github.com/qleex-git/Qleex/commit/9438f707c3d5ca6fa75584abde7112712841e1be))
* **push:** decouple VAPID X509 storage from browser applicationServerKey ([596e21d](https://github.com/qleex-git/Qleex/commit/596e21d8ac348477d6966587de376ac2241c87bc))
* **push:** invalidate stale auth tokens, correct transient failure handling ([4b3901a](https://github.com/qleex-git/Qleex/commit/4b3901a47d6262795bc172f1f03c5a9968b1fdd4))
* **push:** parse VAPID keys as raw uncompressed (gen-vapid.sh form), not X509 ([3524e4e](https://github.com/qleex-git/Qleex/commit/3524e4eeedf03e2ad2a7bcf70ca38296c07d4225))
* **push:** review fixes for native transports (401/403 classify, token locking, interrupts, token validation) ([be554a8](https://github.com/qleex-git/Qleex/commit/be554a870f5f42811245d488fc0594137671d405))
* **push:** session-audit — skip badge-count query for native-only recipients ([df189d3](https://github.com/qleex-git/Qleex/commit/df189d319ab88bc8844f4bd26fff0c9b76f0a86f))
* **referral:** гонка claim отдавала 500, а награду приносила запись за рубль ([ba719a9](https://github.com/qleex-git/Qleex/commit/ba719a95945140bf2b6d996e47356bda96bb0595))
* **salons:** доводка ресурсов по код-ревью — тест защиты, cap при реактивации, sortOrder, FK ([0a2bb8f](https://github.com/qleex-git/Qleex/commit/0a2bb8f4339d74821f238f0078f9b0f4798e4605))
* **scheduling:** последний weekly-only путь цикла (any-master) + гард статуса при назначении ресурса ([0f6d606](https://github.com/qleex-git/Qleex/commit/0f6d6064d41fab727524a72d1d05a5854f99fde5))
* **scheduling:** приложение не стартовало, а салонная запись шла по чужому календарю ([c7ef319](https://github.com/qleex-git/Qleex/commit/c7ef3190d4596e64d62b9aab1b081f541bf151bb))
* **security:** клиент на проде сам задавал свой IP — обход всех лимитов ([bc6cd91](https://github.com/qleex-git/Qleex/commit/bc6cd91a2f9609db07ba68d5fb760cc61db38b2b))
* **security:** токены ботов утекали в логи; шум поллеров; бэкап реже своего SLO ([9ed26c3](https://github.com/qleex-git/Qleex/commit/9ed26c37037ec70d6412c6bbb6abf0cd87335422))
* адресованы находки adversarial-ревью фазы (backend) ([a4652c0](https://github.com/qleex-git/Qleex/commit/a4652c000b809052b86a0282e61f42736b638ca8))
* финальный quality-проход — красные @WebMvcTest + консистентность (backend) ([75913bf](https://github.com/qleex-git/Qleex/commit/75913bf6474945563bde271c79aac4fbce67b914))


### Performance

* **outbox:** fast next-tick retry on failure without same-tick reprocessing ([70fa519](https://github.com/qleex-git/Qleex/commit/70fa51995a5fa64c8b1bbbd0d53e88336b60b737))


### Refactoring

* **catalog:** make the catalog result cap a config lever (M5 close-out) ([e397571](https://github.com/qleex-git/Qleex/commit/e397571007d3ff712d6ef685f3bf06357e2ec81f))
* drop the Jackson workarounds now that Kotlin defaults actually work ([9418737](https://github.com/qleex-git/Qleex/commit/9418737d365f00d41d01a94d556ff11cde8e7fa7))
* **push:** route by (platform, provider) + transports own their payload wire format ([56d5353](https://github.com/qleex-git/Qleex/commit/56d5353ce1af756ec8baba0a6944ab6435d75ebe))

## [Unreleased]

_No unreleased changes._

---

## [1.6.0] - 2026-06-25

Consolidated June release (release-please CI was down since May — this is a manual cut).
Highlights below; full detail in the git log `v1.5.0..v1.6.0`. Migrations V48 → V67.

### Features

- **Master finance module** — P&L report (income + retail − COGS − expenses), operations
  journal («касса»), salon payroll (per-staff statements), MoM deltas, individual-master
  occupancy KPI, monthly net-profit trend.
- **Inventory / stock ledger** — per-service BOM → auto-COGS → true margin, weighted-average
  receive, suppliers + purchase history, low-stock inbox alerts.
- **Off-platform calendar (free CRM)** — phone-stub clients, CSV/vCard/xlsx import + undo,
  master-side recurring & multi-day bookings, waitlist queue + manual offer, CalDAV
  calendar-sync (152-ФЗ PII policy), registration-time stub claim («Вы [имя]?»).
- **Moderation** — `unblock` a BLOCKED master profile (BLOCKED → APPROVED); pre-publish review
  moderation flag; public platform-wide testimonial showcase endpoint.
- Tax piggy-bank calculator; AI-content studio (template provider behind an LLM seam); manual
  cash abonement issue; deposit-by-risk engine (charge gated by the payments flag);
  FULLY_BOOKED day-state + per-master daily booking cap; recurring weekly breaks.
- **Versioned credential encryption** — rotatable keys for calendar-sync + payouts.

### Bug Fixes

- **Sessions** — dedupe «Активные сессии» to one row per device (was growing on every login).
- **Reminders** — isolate per-booking failures in the 24h batch (one failure no longer starves
  the rest of the batch).
- **Outbox handlers** — take entity ids from the payload, not the outbox-event UUID (fixed
  inventory deduction + inbox deep-links being prod no-ops).
- **Finance** — kill MATERIALS-vs-COGS double-count; clamp P&L period to ≤366d; payroll
  dup-statement / salary-cap / upsert-race fixes.
- Deposit risk re-evaluated on reschedule; `VersionedSecretCipher.decrypt` throws on malformed
  input; admin outbox-age surfaced as a first-class health indicator.

### Performance

- Partial index for the налог-копилка revenue SUM.

### Changed

- SMS disabled entirely — email-only auth for now.

---

## [1.5.0] - 2026-05-05

Pre-launch infrastructure hardening + audit closure + payments-flag centralization.

### Added

- **PaymentsFeatureFlag + @OnPaymentsEnabled** ([5480015]) — central abstraction for `app.payments.enabled` gating. Replaces 13 scattered `if (paymentFlowProperties.enabled) throw ...` and `@Component @ConditionalOnProperty(...)` pairs.
  - `paymentsFlag.require(reason?)` для controller / service mutator gates
  - `paymentsFlag.isEnabled` для conditional branching (BookingService, RescheduleCommandService)
  - `@OnPaymentsEnabled` meta-annotation для bean-уровня (HoldExpiry, CreatePaymentRetry, Reconcile, RefundReconcile schedulers)
  - **Default flipped** `PaymentFlowProperties.enabled = false` (matches `application.yml: ${PAYMENTS_ENABLED:false}`)
  - 5 retention schedulers (Binding/DeviceTrust/Reconfirm/Package/GiftCard expiration) **explicitly NOT gated** — run regardless of flag, иначе legacy TTL-rows zombie
- **Release-please automation** ([941c129] / [02a4cff]) — googleapis/release-please-action@v4 на push to master, CHANGELOG generation, version bump в build.gradle.kts через `// x-release-please-version` marker, annotated git tags + GitHub Releases. Auth через "Qleex Release Bot" GitHub App (enterprise GHAS-locked GITHUB_TOKEN bypassed via App installation token).
- **W6 IaC** — OpenTofu + Yandex Cloud provider, modules: vpc, vm, pg, redis, s3, lockbox, dns, staging composition. Terraform Plan (PR) + Apply (manual approval) workflows.
- **W8 Resilience4j** — circuit breaker / retry / timeout на всех external integrations (T-Bank, S3, Telegram, SMS.ru, TG Gateway, Sentry, DaData). Grafana dashboard + Prometheus alerts.
- **W9.5 Yandex CDN** — purge client + portfolio/lifecycle hooks
- **I20 Loki/Promtail/Grafana** — log aggregation stack + 4 LogQL alerts ([7c4feda])
- **I47 quarterly k6 load test** — cron workflow + on-demand drill mode ([60856fb])
- **I49 ADRs** ([349df00]) — 10 records covering core decisions (Spring 4 / Postgres 18 / JWT-refresh / Yandex / dual bots / payments flag / Long money / audit chain / scheduler executor / flag abstraction)
- **Pre-launch operator kit** ([5383329] + [9222fda]) — 11 incident response runbooks, 15 ops-checklists, 6 shell scripts, 5 nginx hardened snippets, 5 Upptime templates, 4 legal templates (152-ФЗ ст. 21)

### Changed

- **Premium master tier removed** ([166365e]) — `subscriptions/` package, `SubscriptionService`, `Subscription*` enums/DTO/Repository, `isPremiumMaster()` call sites, `MasterProfileDto.premium`, `SUBSCRIPTION_*` events. **V24 drops `subscriptions` table** + `idx_subscriptions_master_status` (CASCADE). Future paid plans modelled from scratch.
- **W3.9 architect refactor** — extract subpackages: `audit/chain/` ([4b2a16e]), `payments/fiscal/` ([041006d]), `retention/` ([eab74ee]); SchedulerRegistry + /actuator/schedulers ([5f27eec]); 33/33 schedulers через executor ([a745b8f]); stale feature-flag CI guard ([36e561d])
- **Money widening** — Int → BIGINT для всех money columns. V19/V20/V21 миграции ([cd2cf90]) + 6 remaining kopecks fields post-T-Bank-audit ([6860849])
- **OpenAPI regen** — Springdoc int → double formatting drift fix ([80f7ff2])

### Database

- **V25** — audit hash chain (tamper-evident)
- **V26** — monotonic seq_num + autovacuum tuning ([87fb7ed])
- **V27** — SQL audit fixes ([868fbbe], 17 findings)
- **V28** — remaining audit deferrals + RLS ([a7bd16f])
- **V29** — outbox dead-letter (retry_count, dead_lettered_at, partial index) — F74
- **V30** — drop dead `idx_audit_events_chain_head` (replaced by V26 seq_num seal)
- **V31** — notification_deliveries content columns (subject/html_body/plain_body/text_body) — F47 retry now replays persisted body
- **V32** — audit_events lookup indexes (action+created_at, entity_type+entity_id partial) — F17+F23

### Fixed (audit closures)

- **W11 (2026-05-02)** — full audit closure: 62 findings (1 CRIT / 21 HIGH / 22 MED / 8 LOW). Highlights: F1 XFF rightmost (anti-spoof), F9 (CRIT) AuditHashVerifier OOM cap + truncated metric, F47 NotificationDeliveryRetry now replays persisted body, F60 tbank.refunded backfill ledger Refund row, F77 avatarUrl 152-ФЗ erasure, F79 analytics retention 90d, F80 consent_audit retention 5y, F81 ImageProcessingHandler HEAD-check size, F45 Telegram rate-limiter (25/sec), F46 BotPollerLeaderElection (Redis SET-NX-EX 60s, fail-closed)
- **W12.A/E/B (2026-05-03)** — code-actionable items: F29 findByIdForUpdate, F43+F66 gift-card check rate limit, F48 Telegram HTML escape, F51 sendRawTelegram BotScope, F54 typed status, F70 PackageService.purchasePackage gated, F94 consent deviceId per-user sentinel
- **CI workflow hygiene** — Backend CI Semgrep upload `continue-on-error` ([7fe10e3]); CodeQL workflows на `workflow_dispatch:` only до GHAS enabled; OpenAPI Drift Check S3_CORS_ORIGINS env in workflow ([96dcfc9]); release-please tag-format pinned ([00cddca])
- **axios → 1.16.0** ([1499291]) — 13 GHSA Dependabot alerts (prototype pollution / no_proxy bypass / CRLF injection / DoS) — qleex-web side, mentioned for cross-repo context

---

## [1.4.0] - 2026-05-05

Anchor release. No code changes since 1.3.1 — versioned to mark "pre-offline-settlement" milestone in repo history. See git tag `v1.4.0` ([0ba0971]).

---

## [1.3.1] - 2026-04-14

### Added

- **PAYMENTS_ENABLED feature flag** — `app.payments.enabled` (default: `false`). When disabled, bookings are created without deposit/payment, tips are blocked, card binding is blocked. Earnings display unaffected. ([423341b])

### Fixed

- **Admin lifecycle actor** — `adminCompleteBooking` and `adminMarkNoShow` now use `TransitionActor.SYSTEM` instead of `MASTER`, matching `adminConfirmBooking`. ([930e7bb])
- **Salon master deactivation** — `deactivateMaster` now calls `save()` after setting `isActive = false`. ([930e7bb])
- **Salon client pagination** — in-memory segment filter no longer corrupts `PageImpl` total count. ([930e7bb])
- **Salon schedule clock** — `setVacation` and `setBuffer` reset branches use injected `Clock` instead of `Instant.now()`. ([930e7bb])
- **Salon public listing** — `listPublicSalons` cached with `@Cacheable("public-salons")` to mitigate full table scan. ([930e7bb])
- **Salon deletion guard** — `requestDeletion` now checks the owner's own master profile bookings in addition to salon master bookings. ([930e7bb])

---

## [1.3.0] - 2026-04-11

Salon platform v2 — full salon lifecycle, team management, centralized service catalog.

### Added

- **Salon service catalog** — centralized service management with `V12__salon_service_catalog.sql`, catalog UUID consistency across booking and scheduling ([a83f07b])
- **Salon lifecycle** — profile pause, 2-phase GDPR deletion, provenance cascade ([5021fab])
- **Live floor & team chat** — `arrivedAt` tracking, overrun detection, salon-scoped messaging ([a2f39d8])
- **Allocation engine** — slot scoring, recommendation sort, cross-master recovery ([26ece4a])
- **Client formulas** — smart labels (VIP, at-risk, birthday, high spender) with `V8__client_formula.sql` ([65061fb])
- **Salon booking flow** — service catalog, offerings, any-master slots ([fe45a88])
- **Salon analytics** — service breakdown, peak times, client mix, occupancy ([c874c00])
- **Salon CRM** — visit history, salon-scoped client list, staff attribution ([f25df29])
- **Salon master scheduling** — buffer, vacation, exceptions, time blocks, per-master stats ([194b6b8])
- **Salon dashboard stats** — aggregate KPIs, per-master breakdown, timelines ([e1fee50])
- **Salon calendar** — booking-to-salon-master linkage, grouped calendar API, assignment, slots ([1cac49c])
- **Profile type & virtual masters** — INDIVIDUAL/STAFF profile type, virtual masters CRUD ([111129d])
- **Smart issue routing** — salon alerts with severity and routing ([a592d74])
- **Chat read tracking** — vacation occupancy, salon health score ([0208113])
- **SEO sitemap data endpoints** ([287bd11])
- **Salon discovery** — public reviews aggregation ([e77ee75])
- **Admin salon management** — list, view, force-pause, force-delete ([997f502])
- **Support salon context** — detail view, read-only team chat ([db6cf99])
- **Salon booking creation** — BookingDto salon context, SalonDto reviews ([5a41c5d])
- **Test coverage** — 86 new tests: admin/salon/lifecycle (57 tests), untested controllers (29 tests) ([a6d6b76], [5f99050])

### Fixed

- Support audit — `assignTicket` transactional+audit, SQL whitelist, pagination validation ([02cebf9])
- Admin audit — JSON injection in audit log, N+1 in salon list ([44349dd])
- 14 backend bugs — pessimistic locks, race conditions, N+1, unsafe assertions ([b4bb1a2])
- ServiceId identity — use catalog UUID consistently, add `@Transactional` ([fdf4a78])
- Salon catalog migration NOT NULL crash, booking duration override, CHECK constraint ([8031d5a])
- Timezone validation, booking ref ownership, recovery auth order ([5a9aa4b])
- Bug audit — Clock injection, `@Transactional`, i18n, null safety ([0a77f72])
- MEDIUM bugs — timezone, N+1, completionRate, validation, export consistency ([d10ea66])
- Backend bug audit — ownership, clock, PII wipe, labels, service match ([e6f604a])

### Database

- `V3__staff_password.sql` — staff password hashing
- `V4__otp_email_staff.sql` — OTP for email, staff email field
- `V5__profile_type_and_salon_masters.sql` — profile type, salon master relationships
- `V6__booking_salon_master.sql` — booking salon_id/master_id foreign keys
- `V7__salon_master_scheduling.sql` — salon staff scheduling, team chat
- `V8__client_formula.sql` — client formula, intake forms
- `V9__live_flow_team_chat.sql` — live flow team chat reads tracking
- `V10__profile_salon_lifecycle.sql` — profile/salon lifecycle status
- `V11__team_chat_reads.sql` — team chat read receipts
- `V12__salon_service_catalog.sql` — centralized salon service catalog

---

## [1.2.0] - 2026-04-01

Staff auth, security audit fixes, demo seed data.

### Added

- **Staff email+password auth** — password hashing, security audit fixes (24 issues) ([0cb1a8d])
- **Master createdAt** — exposed in `MasterProfileSummaryDto` for NEW badge ([fdbe8e2])
- **Test accounts** — fixed OTP for local development ([36795ba])
- **Demo seed** — demo masters SQL for local env ([b0ceee3])

---

## [1.1.0] - 2026-03-27

### Added

- **User avatars** — `avatarUrl` field on `User` entity, exposed in `UserDto`, `BookingClientDto`, and `MasterClientDto`. Clients and masters can set their avatar via `PUT /app/me`. ([daa42ce], [bfa7694])
- **Booking status filter** — `GET /app/bookings?status=CONFIRMED` filters bookings by status for both clients and masters. ([a5775f8])
- **Embedded reviews in bookings** — `BookingDto` now includes the associated `ReviewDto` inline, eliminating separate API calls. ([dea1b89])
- **Embedded receipts in bookings** — `BookingDto` includes `receiptUrl` for completed payments, Yandex Go-style payment check UX. ([7dd878f])

### Changed

- CRM client list queries (`MasterClientProjection`) now SELECT and GROUP BY `avatar_url` for display in master's client cards.

### Database

- `V2__user_avatar.sql` — adds `avatar_url TEXT` column to `users` table.

### Migration Guide

No breaking changes. New `avatarUrl` fields are nullable and default to `null`. Existing API consumers are unaffected.

---

## [1.0.0] - 2026-03-26

First production-ready release. Complete backend for the Qleex instant beauty booking platform — a single API serving Telegram Mini App, Web, Android, iOS, Admin, and Support clients.

### Highlights

- **220+ commits** since initial prototype
- **1670+ tests** (unit + integration), 0 failures
- **82 database migrations** (squashed to V1 for clean production start)
- **5 auth methods** — Phone OTP, Email OTP, Telegram Mini App, Telegram Deep-Link, Google/Apple OAuth
- **Full payment lifecycle** — T-Bank two-stage holds, autopay, payouts, promo codes
- **Observability platform** — 7-phase rollout with alerting, SLA tracking, and self-serve analytics

### Auth & Identity

- Phone OTP auth — 6-digit code via SMS, SHA-256 hashed, rate-limited (3 req / 10 min)
- Email OTP auth — same flow via SMTP
- Telegram Mini App auth — HMAC-SHA256 initData verification with replay protection
- Telegram Deep-Link auth — session token + OTP via bot chat
- Google/Apple OAuth — JWKS ID token verification (off by default, feature-flagged)
- JWT access tokens (15 min) + refresh token rotation (30 days) with device binding
- Parallel accounts — one phone number creates both CLIENT and MASTER identities (`AccountContext`)
- Dual Telegram bots — `@QleexBot` (client) and `@QleexProBot` (master) with context-aware auth
- Account deletion — 2-phase GDPR: 24h cooldown, 30-day grace period, PII wipe via cron
- GDPR data export — full personal data in JSON+ZIP (`T1-6`)
- Personal data consent — processing control layer with analytics enforcement

### Booking Engine

- Slot calculation — 15-min stepping with buffer gaps, vacation/exception/weekly priority
- Double-booking prevention — PostgreSQL `EXCLUDE USING GIST` with `btree_gist`
- Booking lifecycle — `PENDING → CONFIRMED → CLIENT_ARRIVED → COMPLETED / NO_SHOW / CANCELLED`
- Reschedule — atomic cancel+validate+create, max 2 per chain
- Multi-service booking — line items, bundle price resolver, combined slot validation
- Recurring bookings — series generation, auto-scheduling via cron
- No-show blocking — clients with 3+ no-shows in 30 days auto-blocked
- Abandoned booking recovery — intent tracking with multi-channel recovery notifications
- Safety nets — race condition → 409, graceful service delete, vacation auto-cancel

### Payments

- **T-Bank acquiring** — two-stage authorization (hold → capture), 7-day hold expiry
- Payment modes — `FULL_CARD`, `DEPOSIT_PLUS_CASH` with `CLIENT_ARRIVED` status trigger
- Saved payment methods — CIT autopay with device trust scoring
- Platform fee — configurable commission with earnings calculation
- Master payouts — payout lifecycle with admin management
- Promo codes — validation, booking integration, admin CRUD
- Tips — 50–10,000₽, 30-day window post-completion, anonymous notifications
- Circuit breaker — T-Bank resilience with exception classification
- Gift cards and service packages — funding resolver for booking payments

### Master Tools

- Profile management — services, schedule, portfolio (S3/MinIO), vanity URLs (`/by-slug/{slug}`)
- Service categories — filterable enum with admin backfill tooling
- Service variants — price tiers with cross-master slot aggregation
- Schedule exceptions — day off / custom hours, max 365, past-date rejection
- Buffer between appointments — 0–120 min configurable gap
- Vacation mode — date range with affected bookings count
- Daily tools — time blocks, reschedule suggestions, morning summary
- Earnings dashboard — daily chart, CSV export, average check, deposit tracking
- Self-serve analytics — per-master revenue, clients, bookings, services
- Profile completeness — computed score with actionable hints

### CRM & Client Management

- Client notes, alerts, and tags (Phase 1)
- Segments, internal rating, predictions, reminder enrichment (Phase 2)
- Visit photos, aftercare guidance, birthday greetings, client export (Phase 3)
- Client reputation — trust/risk signals, `BookingClientDto` with `riskLevel`, `actionHint`
- Favorites — CRUD, enriched list, viewer-context endpoint, popular badge, weighted search

### Reviews

- Rating aggregation with configurable review window
- Master reply to reviews
- Review editing and moderation (admin)
- Paginated review queries
- Review photos (rich content)

### Notifications & Messaging

- Telegram bot — long polling, booking confirmations, cancellations, reminders (24h + 1h)
- In-app notification inbox — event-driven, deduplication, unread count
- Email/SMS booking notifications with delivery tracking
- Deep linking in all notification channels
- Push platform foundation — Web Push, transport abstraction, delivery orchestration
- Per-booking chat — thread abstraction, cursor-based messages, lifecycle policy
- Smart rebooking reminders — eligibility pipeline, multi-channel dispatch
- Waitlist — slot matching engine, offer lifecycle, multi-channel notifications
- Context-aware notification copy — payment details, status badges

### Search & Discovery

- Full-text search — `pg_trgm` + GIN indexes, fuzzy `?q=` with `LEFT JOIN LATERAL`
- Catalog filters — price range, rating, available today, service category
- Geo-search — PostGIS proximity filter, distance badge, nearby toggle
- Next available slot — shared `SlotEngine`, batch enrichment, public endpoint
- Sorting — `MasterSort` enum (relevance, distance, rating, price)

### Admin & Support

- Admin panel — stats, user management, role/status changes, featured masters
- Admin booking management — cancel, confirm, complete, no-show
- Admin bootstrap seeder — transactional convergence on startup
- Support ticket system — conversations, rate limits, internal notes, SLA tracking
- Support panel — read-only bookings and users with pagination
- RBAC — fine-grained permissions for all staff endpoints

### Subscriptions & Salons

- Subscriptions — FREE / PREMIUM with auto-confirm for premium masters
- Salons — CRUD, master invite/remove, salon-scoped filtering

### Observability

- Prometheus metrics + Grafana dashboards
- Structured JSON logging with correlation ID
- Sentry error tracking
- Analytics platform — overview, bookings, users, masters, services, funnel, realtime
- Alert state machine — configurable thresholds, admin notification
- Support lifecycle analytics — assignment, SLA metrics
- Event versioning and quality/readiness endpoint
- `ScheduledJobExecutor` — all 31 scheduler jobs migrated with runtime observability

### Infrastructure

- Docker Compose — dev, prod, monitoring profiles
- Nginx reverse proxy configuration
- CI/CD — GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- OWASP dependency check (weekly)
- Dependabot with auto-merge for patch updates
- Load tests — k6 (5 scenarios), baseline documentation
- Testcontainers for integration tests
- OpenAPI / Swagger UI (`springdoc 3.0.1`)
- Redis caching with `ResilientCacheErrorHandler`
- Rate limiting — Bucket4j per IP with category taxonomy
- Transactional outbox + typed domain events with handler registry
- Media upload — S3 presigned URLs, image processing, magic bytes validation

### Security

- Cloudflare Turnstile CAPTCHA
- `ValidPublicUrl` — strict allowlist, IDN normalization, IP literal ban
- JWT startup guard + OTP constant-time comparison
- `LogSanitizer` + MDC policy — no PII in logs
- `X-Request-Id` sanitization
- CORS — config-driven origins with fail-fast validation
- Security headers, CSRF protection, device binding, reuse detection
- Gitleaks secret scanning in CI
- Per-user upload rate limit
- Webhook anti-flood protection

### Architecture

- Package-by-feature with ArchUnit boundary enforcement
- Command/query separation in admin and booking services
- `BookingService` decomposition — 1437 → 313 lines, 6 extracted services
- Canonical policies — `WaitlistLifecyclePolicy`, `RecurringGenerationPolicy`
- `SlotAvailabilityService` — single source of truth for slot calculation
- `DayAvailabilityResolver` — vacation > exception > weekly schedule priority
- `@Validated` on all 21 `ConfigurationProperties` with domain constraints
- KDoc contracts on service boundaries
- Query count regression harness

### Database

- 82 migrations squashed to single `V1__init.sql` for clean production start
- PostgreSQL 18 with `btree_gist`, `pg_trgm`, PostGIS extensions
- Enum storage as `TEXT` with `CHECK` constraints
- Prices stored in kopecks (`INT`), converted in DTO layer

---

## [0.1.0] - 2026-02-01

Initial working prototype.

### Added

- Phone OTP auth (request + verify)
- Email OTP auth (request + verify)
- Telegram Mini App auth (HMAC-SHA256)
- Telegram Deep-Link auth (OTP via bot)
- Google/Apple OAuth (off by default)
- JWT access + refresh token rotation with device binding
- Master profiles, services, schedule, portfolio (S3/MinIO)
- Booking system with slot calculation, GIST exclusion constraint
- Booking lifecycle: PENDING → CONFIRMED → COMPLETED / NO_SHOW / CANCELLED
- Reviews with rating aggregation
- Payments (T-Bank prod / stub dev)
- Subscriptions (FREE / PREMIUM) with auto-confirm
- Salons (create, manage masters)
- Platform fee and earnings
- Full-text search (pg_trgm + GIN, fuzzy `?q=`)
- Telegram bot: notifications, reminders (24h + 1h), auto no-show
- Transactional outbox + domain events
- Audit log (append-only)
- Admin panel: stats, user management, role/status changes, featured masters
- Support panel: read-only bookings and users
- Rate limiting (Bucket4j by IP)
- Prometheus metrics, structured JSON logging, correlation ID, Sentry
- OpenAPI / Swagger UI (springdoc 3.0.1)
- Flyway migrations V1–V29
- 590 unit + 29 integration tests (Testcontainers)
- CI: GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- Docker Compose (dev + prod + monitoring profiles)
- OWASP dependency check in CI

---

[Unreleased]: https://github.com/qleex-git/Qleex/compare/v1.5.0...HEAD
[1.5.0]: https://github.com/qleex-git/Qleex/compare/v1.4.0...v1.5.0
[1.4.0]: https://github.com/qleex-git/Qleex/compare/v1.3.1...v1.4.0
[1.3.1]: https://github.com/qleex-git/Qleex/compare/v1.3.0...v1.3.1
[1.3.0]: https://github.com/qleex-git/Qleex/compare/v1.2.0...v1.3.0
[1.2.0]: https://github.com/qleex-git/Qleex/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/qleex-git/Qleex/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/qleex-git/Qleex/compare/v0.1.0...v1.0.0
[0.1.0]: https://github.com/qleex-git/Qleex/releases/tag/v0.1.0
