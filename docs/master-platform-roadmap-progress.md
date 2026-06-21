# Qleex master-platform roadmap — трекер прогресса

> Источник истины по прогрессу (переживает сессии). После каждой завершённой задачи (по DoD)
> отметить чекбокс и пересчитать прогресс-бар. План Батча 1: `~/.claude/plans/glittery-sleeping-lemon.md`.
> Стратегия: `docs/master-platform-strategy-2026-06.md`.

Легенда DoD: lint/tsc/vitest/build ✓ · empty/error/loading ✓ · a11y ✓ · RU-строки ✓ · analytics-consent ✓.

---

## Батч 1 — Quick wins + активация (FE, дни)

`[██████████] 100% (9/9)` ✅ Батч 1 завершён

- [x] 1. Combo-запись (sequential) ✓ tsc+lint+107 tests. Доп. **variant-less** услуги (backend resolver требует вариант для variant-ful → ограничил v1). Селектор на date-step (над календарём, не конфликтует с auto-advance); `getSlots`/`useMasterSlots` шлют `serviceIds` (combined duration); payload `additionalServiceIds` (без variant-ids — base price); итог = primary+additionals в confirm. Backend-контракт сверен с `ServiceBundleResolver`.
- [x] 2. Shoppable-портфолио ✓ tsc+lint+21 tests. Editor: per-photo service-`<select>` → `updatePortfolioPhoto` (API готов). Public: «Записаться: {услуга}» чип на фото (`PortfolioCarousel`) → преселект услуги в `BookingSheet` (через `bookingServiceId` state + reset на close). *«внутри меню услуг» — отдельно (Батч 2).*
- [x] 3. Фото-отзывы ✓ tsc+lint+17 tests. `uploadReviewPhoto` helper (review presign) + ReviewForm (до 5 фото, validate, **atomic upload до create** — текст не теряется при ошибке) + `ReviewPhotoStrip` (thumbnail+lightbox) в публичной `ReviewCard` и `MasterReviewCard`. *Модерация: фото наследуют видимость отзыва (public-on-create). Фильтр «с фото» на дашборде — мелкий follow-up.*
- [x] 4. Кликабельная карточка клиента ✓ tsc+lint+tests. onClick (role=button/tabIndex/Enter/Space/focus-ring) на individual+salon списках → 4-таб `ClientCardSheet` (dynamic import). *one-tap «Записать»/«Написать» → Батч 2 (нужен master-create + non-booking chat).*
- [x] 5. Overflow-бейдж кликабельный ✓ tsc+lint+31 tests. Popover со списком скрытых броней (время+клиент, tap→`onSelectBooking`), `aria-expanded`, во всех 3 вью (Day/SalonDay/SalonWeek). +2 новых теста.
- [x] 6. Фикс clobber-бага аллергии ✓ tsc+lint+16 tests. Единый pinned alert-редактор в `ClientCardSheet` (источник = `useClientNote`), удалён из Overview+Notes табов. Тесты обновлены.
- [x] 7. Оптимистичный reschedule ✓ tsc+lint+20 tests. `onMutate` патчит `['calendarBookings']`+`['bookings']` (duration-preserving), `onError` rollback-only (без тоста — callers свои), `onSettled` invalidate. Фиксит C2 (snap-back-then-jump) для соло-мастера. *Deferred-Undo (5с-буфер+flush) → Батч 2 вместе с solo-drag: текущие callers (RescheduleSheet/salon-drag) закрываются on-success, 5с-undo подходит только жесту.*
- [x] 8. keepPreviousData (оба calendar-хука) ✓ tsc+lint+472 tests. Review-fix: `keepPrevious=false` для вторичного nextWeek-запроса (не держать stale при disabled). Views фильтруют по абсолютной дате → stale-недели не мис-рендерятся. *Dimming через `isPlaceholderData` — опц. polish, отложен.*
- [x] 9. Keyboard-шорткаты: T=today, D/3/W=вью ✓ tsc+lint+472 tests. Review-fixes: **e.code** (RU-раскладка), guard на открытый sheet (`sheetOpen||quickAddOpen`)+deps, `3` только для не-салона, meta/ctrl/alt-guard. *(Esc → Radix; N=new → Батч 2.)*

Ops (не код Б1): realtime-чат build-arg + nginx `/ws`.

**Состояние тестов (Батч 1 завершён):** vitest **3667 passed / 3674**. Все изменения Батча 1
регрессий не дают. ⚠️ Остаются ровно **7 pre-existing** падений (НЕ из Батча 1, падают и на чистом
дереве): `BottomNav`×6 + `MasterBottomNav`×1 — `No QueryClient set` (тест-обёртка без
`QueryClientProvider`). Defer: чинить отдельно (эти файлы не трогались).

**Перенесено в Батч 2 (честный carve-out):** one-tap «Записать»/«Написать» на карточке клиента
(нужен master-create + non-booking chat); портфолио-превью внутри меню услуг; deferred-Undo для
reschedule (пара к solo-drag); фильтр «с фото» на reviews-дашборде.

**Не закоммичено** — всё в working tree (qleex-web + docs в Qleex). Скажи «закоммить» — залью.

---

## Батч 2 — Соло-календарь до топ-уровня (FE + BE, ~неделя)

`[█████████░] 88% (11.5/13)` — full scope, 4 инкремента. **Инкременты 1+2+3 ✅; Инкремент 4 частично (C1-«Записать» ✅, A3 pair-chat + C1-«Написать» обоснованно отложены).** План+ревью: `~/.claude/plans/glittery-sleeping-lemon.md`.

**Инкремент 1 — Drag-ядро:**
- [x] A1. BE `POST /app/bookings/{id}/move` ✓ **kotlin-reviewer-ревью + 9/9 tests + compileTestKotlin + outbox regression**. `BookingMoveService` (in-place под pessimistic lock, reuse `findByIdForUpdateWithEnrichment`/`assertBookable(excludeBookingId)`/`BookingConstraintHelper`), `MoveBookingDto`(startsAt/moveId/validateOnly/notifyClient), `MoveIdempotencyGuard`, `DomainEvent.BookingMoved`+data+Outbox(when)+`DomainEventType`, `Booking.startsAt/endsAt` val→var, audit `BOOKING_MOVED`, counter. Не трогает `rescheduleCount`/lead-time.
  - **Review-pass 1 (kotlin-reviewer, применено+тесты):** CRITICAL — idempotency **commit-only** (`isCommitted`-probe + `markCommitted` после flush; rollback не «отравляет» moveId → ретрай переисполняется); HIGH — CAS-гонка убрана редизайном; HIGH — `requireNotNull` client/master id; `@JsonIgnoreProperties` → `BookingReassignedEventData`; dry-run **non-locking** (findById); companion-const.
  - **Review-pass 2 (kotlin + database reviewer, применено+тесты):** 🔴 HIGH(DB-blocking) — **сброс `reminder24hSentAt`/`arrivedReminderSentAt`/`completeReminderSentAt` на move** (иначе scheduler partial-index `*_sent_at IS NULL` никогда не пере-напомнит на новое время) +тест; 🟠 HIGH(kotlin) — `isCommitted`-echo **до** `assertBookable` (schedule-change не превращает replay в 409); 🟠 MEDIUM — `markCommitted` через **afterCommit**-synchronization (post-flush rollback не отравляет); `requireNotNull` в computeDuration; audit +oldEndsAt/newEndsAt; TTL-expiry тест. *Verified: gist EXCLUDE корректно ре-оценивается на UPDATE, audit-hash-chain не затрагивается (триггер на audit_events, не bookings), single-row lock → нет deadlock.* Отложено (pre-existing, не move-specific): async-audit-loss-on-crash, master.user N+1 под локом, buffer-gap.
  - **Notify-handler ✓ ДОДЕЛАНО (Telegram+push+inbox, client-only, gated `notifyClient`):** `BOOKING_MOVED` → `DomainEventDispatchClassifier` (T1-floor) + `NotificationService.notifyBookingMoved` (Telegram) + `BookingPushNotificationHandler`/`PushContentBuilder.buildMovePush` (push) + `NotificationInboxHandler.handleMoveEvent` (in-app, reuse `NotificationType.BOOKING_RESCHEDULED`). +2 теста (notify-when-true / skip-when-false) + обновлены 2 count-assert; compileTestKotlin + notification-regression green. *Email-on-move отложен (нужен новый i18n-шаблон в обеих локалях + plain-text — email-contract caution).*  ✅ Resolved review-Critical: auth = **Bearer-header** → B2 flush через `fetch(keepalive)`, не sendBeacon.
- [x] B1. Порт drag в соло-вью (тултип + ghost; → move-эндпоинт) ✓ tsc+lint+vitest (calendar 178 + 20 hook/view + 7 toggle/pref). `useMoveBooking` (optimistic, lock pendingPatch + ['calendarBookings'] патч, 409-aware toast «время занято»), `bookingsApi.move`, DnD в `CalendarDayView` (Pointer dist 8 / Touch delay 250, single-droppable time-only, drag-end → move с fresh `crypto.randomUUID()` moveId + notifyClient-pref), target-ghost + live time-тултип, `CalendarDragOverlay`, RU a11y. Перс. тогл «Уведомлять» (default ON, `useMoveNotifyPref` SSR-safe). `CalendarBookingBlock.dragTouchAction='pan-y'` (моб. скролл не ломается).
  - **Review-pass (typescript-reviewer, применено):** HIGH — a11y `onDragEnd` ложно объявлял перенос на sub-slot no-op → `candidateStartRef` (reset@start, update@move, read@announce; ordering-independent) + `candidateFor` возвращает null для sub-slot (убирает и ghost-джиттер); HIGH — Popover `onOpenChange(open=true)` guard на `draggingRef`; MEDIUM — ghost FROM-label берёт clipped block-start (commit всё равно от raw booking.startsAt). Отклонено: double-unlock (намеренный paritet с `useRescheduleBooking`, on-error unlock = желаемый rollback). *3day/week drag — вне B1 (multi-column cross-date; план явно single-droppable). onSlotClick для соло — B6.*
- [x] B3. Real-time overlap-ghost (green/red, dry-run) ✓ tsc+lint+vitest (calendar-utils+day-view 82). `hasIntervalConflict(startMs,endMs,intervals)` хелпер (half-open, +5 тестов) в `calendar-utils`; `CalendarDayView` строит in-memory `occupiedIntervals` (non-CANCELLED минус перетаскиваемая = зеркало gist `WHERE status!='CANCELLED'`) → `candidateConflict` красит ghost **зелёный/красный** + «· занято»; red-дроп = snap-back без обращения к серверу + тост «время занято». Серверный gist-409 остаётся арбитром (через `useMoveBooking.onError`). *validateOnly dry-run отложен — клиентский индекс достаточен (принцип «fast optimistic + 409 арбитр»), per-tick сеть не нужна.*
- [x] B2. Deferred-Undo (drag-only, flush-on-background через fetch keepalive, pendingPatch) ✓ tsc+lint+vitest (7 hook + calendar/page регрессия зелёные). Новый `useDeferredMove`: drop → оптимистичный патч (reuse `useBookingLock` pendingPatch + ['calendarBookings'] патч) + 5-сек тост «Отменить»; реальный `/move` только по таймауту; Undo = clearTimeout+restore без сети; **idempotent moveId** (общий timer↔flush); post-buffer **409 → revert + тост «Слот занят»**; коалесинг ре-драга (хранит ОРИГИНАЛЬНый snapshot). **Flush-on-background = `fetch({keepalive,headers:Bearer+X-Device-Id})`** (НЕ sendBeacon — Bearer-auth, review-Critical) на `visibilitychange→hidden`/`pagehide`; in-app unmount (day→week) = commit normally. `CalendarDayView` drag-end → `enqueueMove` (зелёный дроп). `useMoveBooking` удалён (B2 его поглотил — apply-at-drop ≠ commit-later).
  - **Review-pass (typescript-reviewer, применено):** HIGH — beacon-flush не снимал lock → `unlockRef` в `flushBeacon` (иначе pendingPatch висит 30с, блок quick-actions + stale-патч на tab-return); MEDIUM×3 (тесты) — `_resetBookingLockForTests` в beforeEach, +pagehide-тест, seed под прод-ключом `['calendarBookings', weekKey]`; LOW — коммент про hard-nav cleanup↔pagehide ordering.

**Инкремент 2 — Календарь-polish:** ✅ завершён
- [x] B4. Жесты + density (@use-gesture, derived snap-grid) ✓ tsc+lint+vitest(90 unit)+build. `@use-gesture/react@^10` (пин major). Density: позиц.-хелперы (`bookingTopPx`/`bookingHeightPx`/`pxToMinutes`/`computeGridConfig`) + `CalendarTimeGrid` получили опц. `hourHeight` (default 60 → салон/3day/week не тронуты); `useCalendarDensity` (S/M/L=40/60/84, persisted SSR-safe), `CalendarDensityToggle`, `CalendarDayView` прокидывает hourHeight во ВСЮ позиц.+drag-математику (snap остаётся 15-мин minute-based). Жесты на скролл-контейнере: гориз. swipe (axis:'x', filterTaps, touch-only) → день±1; pinch → density-step. dnd-kit владеет long-press блока — конфликта нет.
  - **Review-pass (typescript-reviewer, применено):** HIGH — `touch-action: pan-y` на контейнере (иначе нативный pinch-zoom стрелял вместе с density-pinch); MEDIUM — сброс `didScroll` на смену `hourHeight` (иначе viewport дрейфит на чужое время); LOW — NextCard «через 0 мин»→«скоро». Отклонено: overlapping-`next` (соло-мастер не может иметь пересекающихся active — gist `no_master_double_booking`), onSlotClick-arity (соло не получает onSlotClick). Тест: `@use-gesture` мок в day-view-тесте (jsdom глотает synthetic-клики).
- [x] B5. Idle-gap + «Сейчас/Далее» + refetchInterval ✓ tsc+lint+vitest. `computeFreeWindows(working,busy,minMin)` (инверсия слотов, merge+subtract, +5 тестов); `CalendarDayInsights` — чипы «свободно N мин · HH:MM–HH:MM» (≥30мин, исключает CANCELLED/COMPLETED/NO_SHOW) + хедер-карта «Сейчас» (progress+remaining) / «Далее» (countdown) на ОДНОМ 30-сек тике (SSR-safe). `useCalendarBookings` +`refetchInterval:60_000` (пауза в фоне; `select:applyPendingPatches` переживает — не конфликтует с deferred-undo). Fill→walk-in отложен в B6 (`onFillGap` prop готов).
- [x] A4. Gap-score в slot-DTO ✓ (BE) compileKotlin+SlotEngineTest(+2 теста). `SlotDto`+`gapScore:Int?`/`recommendationReason:String?` (nullable, additive); `SlotEngine.findSlotsForDay` считает `computeGapScore` per-slot; `SalonCatalogService` `50`→`slot.gapScore`.
  - **Review-pass (kotlin-reviewer, применено):** MEDIUM — `computeGapScore` фильтрует bookings по текущему окну (split-day schedule иначе раздувает score; +тест на это); LOW — fallback `?:100` (= engine no-bookings default) + коммент что RECOMMENDED-сорт = label-only (ranking отложен).
- [x] C2. Портфолио-превью в меню услуг (FE) ✓ tsc+lint+vitest(13). `ServicesSection` группирует УЖЕ загруженный `master.portfolio` по `serviceId` (БЕЗ доп. запроса — лучше плана с `useServicePortfolio`) → strip из ≤4 `next/image`-тумбов + «+N» под услугой; тап карточки по-прежнему выбирает услугу. Threaded `portfolio` из `MasterProfilePage`.
- [x] C3. Reviews «с фото» фильтр (FE) ✓ tsc+lint+vitest(5). `app/master/reviews` — сегмент «Все (N)»/«С фото (N)» (показ только если есть фото-отзывы), `r.photos.length>0`.

**Инкремент 3 — Walk-in (отд. гейт):** ✅ завершён
- [x] A2. Walk-in create + find-or-create User + dup-lookup(scoped) + auto-promote + lastServiceId ✓ (BE) compileKotlin + WalkInBookingServiceTest(8) + ClientLookupServiceTest(6) + bookings/clientnotes пакеты (517) зелёные. **V36** (`WALK_IN` в `chk_booking_source`, mirror V18); `BookingSource.WALK_IN`; `WalkInBookingService` (dedicated, mirror BookingMoveService — skip email/abuse/lead-time, KEEP assertBookable+gist, find-or-create phone-stub через `RegistrationService.findOrCreateUser`, past-bound 12ч, status CONFIRMED, no outbox/self-notify, audit); `WalkInBookingDto`; `POST /app/bookings/walk-in`. **Auto-promote = бесплатно** (естественный identity-reuse: stub → real OTP-verify попадает в `Existing`-ветку). **Dup-lookup** `GET /app/masters/me/clients/lookup?phone=` (scoped через `existsByMasterIdAndClientId` — НЕ oracle; rate-limit 30/мин/мастер `ClientLookupRateLimiter`; audit `matched:true/false` без сырого телефона; masked `+7***`; + lastServiceId/lastVisit/completedVisits). `ClientLookupDto`.
  - **Review-pass (security-reviewer, применено):** 🔴 HIGH — clientId-путь без ownership-чека → `existsByMasterIdAndClientId`-гейт (нельзя привязать чужой userId) +тест; 🔴 HIGH — оба clientId+phone → reject (не молча favoring) +тест. Принято/задокументировано: rate-limit single-pod (прод=1 VM), Instant-сериализация (тот же паттерн, что в BookingMoveService — работает), blank name/phone (isNullOrBlank/normalizer).
  - **+Фикс pre-existing:** `BookingControllerTest` не имел `@MockitoBean bookingMoveService` с Инкремента 1 (запускал отд. классы, не WebMvcTest) → добавил move+walkIn моки; `ClientNoteControllerTest` += clientLookup mock.
- [x] B6. Соло QuickAdd + tap-create + client-picker ✓ tsc+lint+vitest(WalkInBookingSheet 4 + page/calendar 202) + build. `bookingsApi.walkIn` + `crmApi.lookupByPhone` (+`ClientLookup`); `useWalkInBooking` (invalidate calendar+crm, 409-toast) + `useClientLookup` (debounced, 429/400→silent-null); `WalkInBookingSheet` (соло — услуги из profile, 2-режима пикер «Из базы»/«Новый», recent-clients empty-state, name/phone-фильтр, **dup-detection-чип «Это Аня?» → preselect lastServiceId**, notify-тогл для consented). Wired `onSlotClick`(tap-слот) + idle-gap **Fill**(B5 onFillGap) → walk-in sheet; **N**-шорткат (new walk-in). *NL quick-add (chrono-node) отложен — план явно «power-lane», не default.*

**Инкремент 4 — Pair-chat (отд. дизайн+ревью; план `glittery-sleeping-lemon.md`, 4 фазы, флаг-OFF):**
- [x] C1-«Записать» — walk-in с карточки клиента (preset client + lastServiceId)  *(см. ниже)*
- [x] **Фаза 0** — V37 миграция (nullable booking_id + (master_user_id,client_id) + partial-UNIQUE + CHECK) + `BookingChatThread` @OneToOne→@ManyToOne(nullable) + `participants()` чокпоинт. *(коммит `722dda67`)*
- [x] **Фаза 1** — ChatService booking-null-safety рефактор (ноль изменений поведения): participants-based toDto/listInbox/unread, `findThreadsForUser` LEFT JOIN + widened WHERE, inbox-DTO nullable. +ChatRelationshipThreadIntegrationTest (real-PG). Ревью kotlin+database, фиксы `e002415e`.
- [x] **Фаза 2** — relationship policy + endpoints + нотификации, **флаг-OFF** (`app.chat.pair-chat.enabled`). `RelationshipChatPolicy` (canInitiate=prior-relationship через **MasterProfile.id**+не-blocked); `PairChatProperties`/`PairChatFeatureFlag` (kill-switch); `sendDirectMessage`/`sendMessageByThread`/`getMessagesByThread`/`markReadByThread` (threadId-адресация, flag-gate на всех путях, block re-check на каждом send, per-master initiate rate-limit, audit `CHAT_PAIR_INITIATED`); V38 hardening (CHAT_THREAD enum, exclusive ck_bct_scope, FK ON DELETE CASCADE); `ChatMessageEventData`/inbox-DTO nullable bookingId/serviceName → ChatNotificationHandler/PushContentBuilder/DeepLinkBuilder thread-deeplink; endpoints `POST /clients/{clientId}/chat` + `GET/POST /chat/threads/{threadId}/messages`+`/read`. Тесты: RelationshipChatPolicyTest + ChatServiceRelationshipTest (negative: flag-OFF/no-rel-403/non-participant-403/blocked-403/idempotent-reopen). Ревью kotlin+security (0 CRITICAL/HIGH security; core authz/IDOR/block/kill-switch verified), фиксы применены (TOCTOU double-audit, markRead flag-gate, rate-limit null-flag).
- [ ] **Фаза 3** — FE pair-chat (`NEXT_PUBLIC_PAIR_CHAT_ENABLED` OFF): chatApi threadId-методы + openClientChat, useChat адрес-обобщение, ChatSheet initiate-mode, «Написать» на ClientCardSheet, bookingless-inbox-строки. **+ релиз-гейт: проверить 152-ФЗ legal-acceptance покрывает переписку (иначе one-time PD-acceptance).**
  > **Гейт флаг-ON (Фазы 2-4):** до прод-флипа — verify legal-acceptance покрывает messaging + retention TTL для bookingless-сообщений + runtime kill-switch подтверждён. Фазы 0-1 инертны/behavior-preserving (шипятся свободно), Фаза 2 за флагом-OFF.

⚠️ Ревью-Critical (фиксить по ходу): auth-транспорт flush'а (cookie vs header), реальная moveId-идемпотентность, walk-in cross-account safety.

---

## Батч 3 — Киллер-фича «Возврат клиентов» (BE + FE)

`[░░░░░░░░░░] 0% (0/N)` — детализировать перед стартом

- [ ] attribution-writer (convertedBookingId/convertedAt)
- [ ] RetentionController (dashboard + at-risk)
- [ ] bulk-dispatch wrapper
- [ ] recovered-revenue read-model
- [ ] FE-панель «Возврат клиентов» + карточка перезаписи в completeBooking
- [ ] email-контракт (8 заголовков, consent, unsubscribe, дедуп)

---

## Разбивка на батчи

- **Батч 1 — Quick wins + активация (FE, дни).** combo · shoppable-чип · фото-отзывы · кликабельный CRM+rebook · overflow · clobber-фикс · оптимистичный reschedule+Undo · keepPreviousData · шорткаты.
- **Батч 2 — Соло-календарь до топ-уровня (FE + BE, ~неделя).** move-эндпоинт (in-place) · соло walk-in create · порт drag в соло-вью · жесты/density · idle-gap+«Сейчас/Далее» · quick-add chrono · gap-score в slot-DTO · портфолио в меню услуг.
- **Батч 3 — Киллер-фича «Возврат клиентов» (BE+FE).** attribution-writer · RetentionController · bulk-dispatch · recovered-revenue · FE-панель + карточка перезаписи · email-контракт.
- **Батч 4+ — Бэклог.** pre-publish модерация фото-отзывов · runtime-config флаг-эндпоинт · Tier 1 (авто-добивка окон, граница/выгорание, склад/маржа) · polish (resize, ⌘K, week occupancy) · comms/reviews (чат-диплинк, quick-replies, reviews-дашборд) · schedule-editor (bulk-apply, funnel collapse, FULLY_BOOKED) · аналитика (no-show+occupancy) · Tier 2 (payments/ФНС: депозит по риску, налог-копилка, AI-студия, абонементы) · Tier 3 (AI-ресепшен, instant-payout, demand-heatmap).
