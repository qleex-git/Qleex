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

`[██████████] 100% (13/13)` — full scope, 4 инкремента. **Инкременты 1+2+3 ✅; Инкремент 4 ✅ (C1-«Записать» ✅; pair-chat A3 + C1-«Написать» — Фазы 0-3 ✅ за флагом-OFF, флаг-ON ждёт легал-гейта).** План+ревью: `~/.claude/plans/glittery-sleeping-lemon.md`.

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
- [x] **Фаза 3** — FE pair-chat (`NEXT_PUBLIC_PAIR_CHAT_ENABLED` OFF, FE `3edafd7`): chatApi `openClientChat`/`sendByThread`/`listByThread`/`markReadByThread`; `useChat` обобщён на адрес `{kind:'booking'|'thread'}` (строка = booking, обратносовместимо); **отдельный `PairChatSheet`** (initiate→thread, seed-кэш для мгновенного показа первого сообщения, синхронный double-fire guard) — переиспользует data-layer (useChat+chatApi+ChatBubble), но без booking-машинерии живого ChatSheet (нулевой blast-radius); «Написать» на ClientCardSheet за флагом; inbox null-safe для bookingless-строк (роутинг booking→ChatSheet / bookingless→PairChatSheet). BE-добивка `9c3f612a` (`OpenDirectChatResultDto` → FE узнаёт threadId). Тесты: flag-matrix + «Написать»-gating + initiate→thread + double-fire guard. Гейты: tsc+lint+vitest 3752+build зелёные; typescript-review применён.
- [x] **Доводка до топ-уровня (2026-06-21):** закрыты все пропуски Фаз 2-3 + гейты Фазы 4 (кроме hot-reload kill-switch — by design restart-bound). BE `2715013d`: threadId `/info` + report (`POST .../messages/{id}/report`→SAFETY-тикет) + block/unblock/pref обобщены на booking-OR-thread id; **retention-защита V39** (`support_tickets.thread_id` FK + CHECK «COMPLAINT таргетит booking ИЛИ thread»; purge spares thread-linked open tickets; relationship-msgs наследуют 730d TTL) — доказано real-PG тестом; метрики `pair_chat.initiate{result}`/`pair_chat.report`/`chat.inbox.truncated` + log на 500-cap. FE `70b94d5`: `infoByThread`/`reportByThread`, unblock-кнопка, inbox-меню для bookingless (threadId), CHAT_THREAD→`/chats?thread=` deep-link, **CHAT_KEY reorder `['chat',id,kind]`** (id-prefix чинит ~7 booking-инвалидаций — locked тестом). kotlin+database+typescript ревью применены (DB-CRITICAL CHECK + kotlin-HIGH requireNotNull зафикшены). Runbook `docs/runbooks/pair-chat.md`.
  > **Гейт флаг-ON — статус:** (1) **152-ФЗ ✅** — pd-consent §3 теперь перечисляет «Переписка между мастером и клиентом» (договорная основа ст.6 ч.1 п.5, без отдельного согласия — как сервис-уведомления; реклама 1:1 запрещена ToS). (2) **Retention TTL ✅** — 730d глобальный + защита репортнутых. (3) **Kill-switch:** `app.chat.pair-chat.enabled` hard-блокирует все пути серверно; **restart-bound** (`@ConfigurationProperties`) — флип = `.env.prod` + recreate, не hot-reload (задокументировано в runbook). Включение: staging→canary→прод-флип (Фаза 4), оба флага вместе. Фазы 0-1 инертны; Фазы 2-3 за флагами-OFF; ничего не задеплоено.

⚠️ Ревью-Critical (фиксить по ходу): auth-транспорт flush'а (cookie vs header), реальная moveId-идемпотентность, walk-in cross-account safety.

---

## Батч 3 — Киллер-фича «Возврат клиентов» (BE + FE)

`[██████████] 100% (6/6)` ✅ — **завершён 2026-06-21 (детализировано 2 explore-агента).** Стратегия права: ~80% движка
УЖЕ в проде. Существует ВЕСЬ автоматический rebook-pipeline (`com.qleex.retention`): daily-cron
`RebookReminderScheduler` → `findRebookCandidatesKeyset` (at-risk detection) → eligibility →
recommendation (`NextSlotService`+deeplink) → `RebookDispatchService` → outbox → `RebookNotificationHandler`
(Inbox+Telegram+Push) + `ChatRebookCardHandler` (chat-card). Всё gated (quiet-hours+opt-out
`REBOOK_REMINDERS`), cooldown-ledgered (`retention_reminders`). `RetentionReminder` **уже имеет**
`converted_booking_id`/`converted_at` (+индекс+FK) — **никто не пишет**. At-risk данные (segment=LAPSED,
riskLevel, overdueByDays, predictedNextVisit) считаются в `ClientCrmAssembler` и едут на `MasterClientDto`
(`GET /app/masters/me/clients?segment=LAPSED`). FE clients-page УЖЕ имеет LAPSED-фильтр + AT_RISK-лейблы +
overdue-бейдж + «Записать»/«Написать». Гэп = **master-facing surface + attribution + recovered-revenue**.

- [x] **Инкр.1 — attribution-writer (BE)** ✅ unit-tested (RebookAttributionServiceTest 3/3 + BookingServiceTest green).
  `RebookAttributionService.markConverted` (окно `app.rebook.attribution-window-days=30`) + `RetentionReminderRepository.findAttributable`
  (most-recent DISPATCHED, not-converted, в окне) → wire в `BookingService.create` (runCatching, non-fatal, trailing-default dep).
- [x] **Инкр.2 — recovered-revenue read-model (BE)** ✅ `RetentionRevenueQueries` (`recoveredKopecks`/`recoveredCount`/`sentCount`)
  — JOIN `retention_reminders.converted_booking_id → bookings`, только COMPLETED, period by `completed_at` (консервативно).
  Зеркало `BookingRevenueQueries.grossKopecksForMaster`.
- [x] **Инкр.3 — RetentionController + RetentionService (BE)** ✅ unit-tested (RetentionServiceTest 3/3). `GET /retention/summary`
  (recovered ₽ + counts + at-risk-ready count) + `POST /retention/remind` (one-tap bulk → master-scoped candidate-repo
  `RebookManualCandidateRepository` → reuse eligibility→recommend→dispatch chain; quiet-hours/opt-out/cooldown honored;
  skip-reason breakdown; cap `maxManualBatch=200`; audit `RETENTION_MANUAL_REMIND`).
  > ✅ **RetentionEngineIntegrationTest 3/3 real-PG** (detection + attribution + recovered-revenue) — прогнан 2026-06-21
  > (daemon починился на Gradle 9.5.1). Закрыт пропуск из коммита `8b5c07a6`.
- [x] **Инкр.4 — FE-панель «Возврат клиентов»** ✅ (FE `69fb00b`): новая master-страница `/master/win-back` (routes.ts: rewrite +
  3× cross-context deny + route-test, зеркало `/promote`; +`MasterSidebar`/`MasterBottomNav` nav per
  [[feedback_new_page_routing_discipline]]). Список at-risk (reuse `useInfiniteClients?segment=LAPSED`) + summary-карта
  (recovered ₽) + bulk «Напомнить всем» (`useRemindAll`) + tap-row→ClientCardSheet «Записать»/«Написать». `retentionApi`
  (`summary`/`remind`) + `useRetention` хуки. Гейты: tsc/lint/vitest/build зелёные; typescript-review применён.
- [x] **Инкр.5 — карточка перезаписи на чек-ауте (FE)** ✅ (FE `69fb00b`, pure-FE). `RebookAtCheckout` — после
  master-COMPLETE в `BookingDetailSheet` всплывает «Записать [клиента] снова?» → переоткрывает walk-in preset
  (тот же клиент + последняя услуга). BE-эндпоинт не понадобился (переиспользует существующий walk-in flow).
- [x] **Инкр.6 — email-leg (BE, email-templating contract)** ✅ (BE — в этом коммите). Net-new
  `email-src/rebook-reminder.tsx` (зеркало abandoned-recovery, без urgency) → compiled `rebook-reminder.html` +
  hand-written `.txt` + **arg-free** i18n (`rebook-reminder.subject/preview` + `rebookReminder.smallCapsLabel/heading/intro`,
  time-row reuses `booking.when`) в ОБОИХ бандлах + `RebookReminderContentBuilder` (nullable serviceName/nextSlotAt
  fallbacks, master-tz slot, AUTO_GENERATED RFC-3834) + façade + `EmailPreviewFixtures` seed + ALL_TEMPLATES +
  PurposeCategory `ENGAGEMENT` + golden snapshot (RU/EN). **Wired не в `RebookNotificationHandler`, а в
  `BookingEmailSmsNotificationHandler`** (там вся email-оркестрация; abandoned-recovery — тот же прецедент):
  `REBOOK_REMINDER`→`supportedTypes`+`handleRebookReminder`→`processDelivery`. Outbox фанит каждый event на ВСЕ
  matching handlers → inbox/TG/push из `RebookNotificationHandler` продолжают работать рядом. 38-ФЗ marketing-gate +
  `REBOOK_REMINDERS` unsubscribe уже были (count==5). Тесты: render×locale + snapshot + registry-audit +
  `RebookReminderContentBuilderTest` (8) + handler-wiring (2). **DARK by default** — реально шлёт только когда
  `EMAIL_FEATURE_ENABLED_CATEGORIES` ⊇ `REBOOK_REMINDER`/`ALL` (staged-rollout по дизайну).

---

## Батч 4 — Tier 1 остаток (Трек A, без денежного рельса)

`[██████████] 100%` — **#12 ✅ · #11 ✅ · #13 ✅ — весь Tier 1 / Трек A закрыт (2026-06-22).** По §6 стратегии Трек A:
«Возврат клиентов» (Батч 3 ✅) → **авто-добивка окон (#12)** → граница/выгорание (#13) → склад/маржа (#11). Дальше — Tier 2/3 за гейтами (платёжный рельс / AI-провайдер).
Как и Батч 3 — упаковка уже-готовых движков, не проект с нуля.

### #12 — Авто-добивка окон из waitlist (BE+FE)
Explore-вывод: движок УЖЕ end-to-end — `WaitlistEventHandler` (cancel/reschedule) → `WaitlistService.evaluateWaitlistForDate`
(lock per master+date, skip-if-offer-pending) → `WaitlistMatchingService.findMatchingEntries` (реальная доступность через
`SlotEngine`) → `WaitlistOfferService.issueOffer` (OFFERED+60мин, optimistic-lock) → `WaitlistNotificationHandler`
(Inbox/TG/Push/Email) + hourly `WaitlistScheduler` progression-to-next. Funnel-метрики есть. Гэпы узкие:
- [x] **Инкр.1 — Loyalty-ranked offer (BE)** ✅ — был FIFO (`eligible.first()`). Новый `WaitlistRankingService` ранжирует
  eligible по детерминированному loyalty-скору (reuse `ClientCrmAssembler.assembleSlim`: segment + totalVisits +
  internalRating, FIFO как tiebreaker); вклинён в `evaluateWaitlistForDate` перед offer. Matcher не тронут
  (его FIFO-тест зелёный). Метрика `waitlist.offer_rank{segment}`.
- [x] **Инкр.2 — No-show тоже триггерит (BE)** ✅ — BOOKING_NO_SHOW добавлен в `WaitlistEventHandler.supportedTypes` +
  DRY-extract `handleFreedSlot(payload, reason)` (cancel/no-show шарят) → освободившийся по неявке слот переотдаётся листу. +тест.
- [x] **Инкр.3 — Race-safe one-tap claim (BE+FE)** ✅ — `WaitlistClaimService` (намеренно **non-@Transactional**:
  каждый `createBooking` — своя tx, gist-проигрыш на слоте → пробуем следующий) валидирует offer (owns / OFFERED /
  не истёк) → `getAvailableSlots` → `createBooking` (бронит + конвертит entry через существующий `markBookedIfMatching`,
  race-safe на gist anti-double-book). `POST /app/waitlist/{id}/claim`. Метрика `waitlist.claim{result}`. FE:
  `useClaimWaitlist` + claim-кнопка в `WaitlistSheet` OFFERED-состоянии. Тесты: 6 BE (success / race-retry / expired /
  not-offered / slot-taken / wrong-client-404) + FE claim-button. tsc/lint зелёные.
- [x] **Инкр.4 — Fill-rate метрика (BE)** ✅ — `waitlist.fill_latency` таймер (offer→booking) в `markBookedIfMatching`
  (только offer-driven конверсии, у которых есть `offeredAt`); fill-rate = offered/booked из существующих счётчиков. +тест.
  *«Авто-заполнено N окон» master-surface — отложено (тонкий FE-follow-up, не блокирует движок).*

**Ревью-харденинг #12 + DB-аудит (kotlin + database reviewers, 2026-06-22):** claim — per-entry lock
(анти-double-book), fetch-join (LazyInit на non-@Transactional), typed `conflict=SLOT_TAKEN` маркер вместо
message-match, +contention-тест; **C1** — partial unique + status-filtered dedup (re-entry после
CANCELLED/EXPIRED); handler — full stacktrace; `masterProfileId` rename. **Миграция V44** (db-review followups):
C1 partial unique + waitlist/retention `converted_booking_id` ON DELETE SET NULL (H1/H3) + `idx_waitlist_entries_master_id`
(H5) + chat last-sender index (M1) + `moderation_reason_category` CHECK (M2) — applies clean (real-PG int-test).
*Отложено с обоснованием: H2 (PII — NOT NULL audit-FK, теоретично при soft-delete), H4/M3/M4/M6 (premature / concurrent-area / test-infra).*

### #13 — Граница / анти-выгорание (BE+FE) ✅ COMPLETE Инкр.1–3 (2026-06-22)
maxBookingsPerDay (null = без лимита; фича инертна до opt-in, **без флага**; «выходной» уже был — DAY_OFF
schedule-exception). Только **individual**-профили (`effectiveDailyBookingCap`; для SALON_OWNER счёт был бы
salon-wide → вне scope).
- [x] **Инкр.1 — модель + race-safe write-reject (BE)** ✅ (`cb5d74c1`) — V49 `master_profiles.max_bookings_per_day`
  int + CHECK(NULL OR 1..50); entity + `effectiveDailyBookingCap`; Upsert/Response/Set DTO (0=без лимита→NULL
  sentinel); updateProfile preserve-on-omit + таргет `PUT /max-bookings-per-day` (зеркало /buffer; поле скрыто на
  public-view). Два слоя: **SlotEngine** скрывает полный день (read) + **BookingDailyCapGuard** режектит client
  create/reschedule (write, race-safe `pg_advisory_xact_lock(masterHash, epochDay)` до COUNT — create-путь НЕ
  держит per-master lock, только gist EXCLUDE на overlap). Client-shield: walk-in/move мастера НЕ кэпятся, но
  считаются. Тесты unit + real-PG integration (V49/advisory-lock/count/slot-hide/e2e reject); kotlin+database
  review **APPROVE** (0 crit/high).
- [x] **Инкр.2 — slot-hide на остальных поверхностях (BE)** ✅ (`77b52e5d`) — next-slot / reschedule-suggestions /
  waitlist-matching / any-master через `effectiveDailyBookingCap`. Отложено (TODO в коде): каталог
  (MasterSearchProjection-геттер нужен) — forward-looking, бэкстопится /slots + write-guard.
- [x] **Инкр.3 — FE настройка (web)** ✅ (`da89939`) — `MaxBookingsSelector` на /master/schedule (зеркало
  BufferSelector, debounced `PUT`, пресеты [0,3,5,8,10,15], **individual-only**). `maxBookingsPerDay` hand-widened
  в api.ts (native после след. OpenAPI regen). tsc/lint/build/тест green.

### #11 — Складской учёт → истинная маржа (BE+FE)
Детализирован explore 2026-06-22. **Полностью изолирован** (новый пакет `com.qleex.inventory`; `InventoryDeductionHandler`
аддитивен через outbox-fanout — BookingService не трогаем; COGS в отдельной ledger-таблице, не колонкой на
`BookingServiceItem`, который правит параллельная сессия → zero file-collision). Деньги — kopecks BIGINT (Long); количество —
**integer milliunits** (1 unit = 1000, как kopecks; без float/BigDecimal). COGS = `unit_cost_kopecks * qty_milliunits / 1000`
(Long, делим последним).
- [x] **Инкр.1 — Инвентарь-модель + CRUD (BE)** ✅ — V45 (`inventory_items` master_id→master_profiles + `service_materials`
  BOM service_id→master_services × item; CHECK + full FK-индексы (не partial, урок H5); `@Version` на stock) + entities +
  repos + `InventoryService` (CRUD материалов + BOM per-service, master-scoped ownership, flag-gated; dedupe BOM-строк) +
  `InventoryController` (`/app/masters/me/inventory`, MASTER) + DTOs (kopecks/milliunits integer, без float) +
  `InventoryProperties` (`app.inventory.enabled` default OFF). 9 unit-тестов + V45 применяется чисто (real-PG int-test). ktlint-чисто.
- [x] **Инкр.2 — Списание на BookingCompleted (BE)** ✅ — **V47** `material_consumptions` ledger (booking_id→bookings
  ON DELETE SET NULL, master_id, service_id, `material_cost_kopecks` snapshot, UNIQUE(booking_id,service_id) idempotency-backstop) +
  `InventoryDeductionService` (BOOKING_COMPLETED/AUTO_COMPLETED → reload booking serviceItems → count-per-service → per-service BOM:
  списать stock (clamp@0, `@Version`) + COGS `unit_cost*qty*count/1000` → consumption-row; **идемпотентно** existsByBookingId;
  inactive-материалы пропускаются) + `InventoryDeductionHandler` (аддитивный outbox-fanout, best-effort, не ломает sibling-handlers).
  Flag-gated. 7 тестов (deduct/idempotent/flag-off/clamp/combo×2/inactive/no-BOM) + V47 real-PG int-test + context boots. ktlint-чисто.
- [x] **Инкр.3 — Истинная маржа в аналитике (BE)** ✅ (`2d357526`) — `materialCostKopecks`/`marginKopecks` в `MasterDashboardDto`
  + `ServiceBreakdownItem` (margin = gmv/revenue − COGS дефолтом DTO → off-feature/salon-вызовы корректны); `MasterSelfAnalyticsQueries`:
  SUM(`material_cost_kopecks`) за период по `consumed_at` (полуинтервал, как sibling revenue-запрос) в дашборде + ОТДЕЛЬНЫЙ
  per-service `Map<serviceId,COGS>` (не join — иначе fan-out против payments/reviews LEFT JOIN), мерж в Kotlin. +2 margin-теста
  (dashboard/per-service) + ordered-stub фиксы. tsc/ktlint-чисто, пакет analytics зелёный.
- [x] **Инкр.4 — FE** ✅ (`5634434` + ревью-фиксы `fe0ccd4`) — `/master/inventory` (CRUD материалов + per-service BOM-редактор,
  ₽↔копейки / ед↔миллиед на FE) + «Себестоимость»/«Маржа» KPI+колонки в `analytics/page.tsx`; всё за `NEXT_PUBLIC_INVENTORY_ENABLED`
  (default OFF, зеркалит backend 404-гейт; `notFound()` гард). API + `useInventory` хуки; навигация (sidebar+bottom, gated);
  routes discipline (rewrite + client/admin/support reject + parity/ROUTE_MATRIX/snapshot-тесты, [[feedback_new_page_routing_discipline]]);
  runtime-config probe + .env.example. typescript-ревью → фиксы (BOM-save блок вместо тихого drop, error-state, отрицат. маржа красным).
  tsc 0, lint 0, vitest 3824/3824 (+page 7/7), build 0. DTO-поля добавлены вручную в `api.ts` (OpenAPI не регенерили).

> **➡️ Продолжение (2026-06-22): #11 = ядро склада/маржи; расширяется до полного финмодуля** — план `~/.claude/plans/pure-seeking-pudding.md` (одобрен). Добавляет: **payment-независимый ДОХОД** (чинит ₽0 без онлайн-оплат — критичный first), топ-уровень склада (движения/приёмка/поставщики/инвентаризация/retail/срок-годности/reorder/low-stock), расходы+P&L (бьюти-пресеты), ЗП/команда (по `salon_master_id`!), налог/ФНС (за `app.payments.enabled`), финдокументы/касса, витрина+MoM-дельта, IA (секция «Финансы» + «Склад» с табами). Прогноз/AI → strategy-doc §5 Tier 3 (отложено). Новые миграции — **V50+** (V45–V49 заняты).

---

## Разбивка на батчи

- **Батч 1 — Quick wins + активация (FE, дни).** combo · shoppable-чип · фото-отзывы · кликабельный CRM+rebook · overflow · clobber-фикс · оптимистичный reschedule+Undo · keepPreviousData · шорткаты.
- **Батч 2 — Соло-календарь до топ-уровня (FE + BE, ~неделя).** move-эндпоинт (in-place) · соло walk-in create · порт drag в соло-вью · жесты/density · idle-gap+«Сейчас/Далее» · quick-add chrono · gap-score в slot-DTO · портфолио в меню услуг.
- **Батч 3 — Киллер-фича «Возврат клиентов» (BE+FE).** attribution-writer · RetentionController · bulk-dispatch · recovered-revenue · FE-панель + карточка перезаписи · email-контракт.
- **Батч 4+ — Бэклог.** pre-publish модерация фото-отзывов · runtime-config флаг-эндпоинт · Tier 1 (авто-добивка окон, граница/выгорание, склад/маржа) · polish (resize, ⌘K, week occupancy) · comms/reviews (чат-диплинк, quick-replies, reviews-дашборд) · schedule-editor (bulk-apply, funnel collapse, FULLY_BOOKED) · аналитика (no-show+occupancy) · Tier 2 (payments/ФНС: депозит по риску, налог-копилка, AI-студия, абонементы) · Tier 3 (AI-ресепшен, instant-payout, demand-heatmap).
