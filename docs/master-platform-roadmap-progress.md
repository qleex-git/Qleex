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

`[███░░░░░░░] 31% (4/13)` — full scope, 4 инкремента. **Инкремент 1 (drag-ядро) — ✅ завершён.** План+ревью: `~/.claude/plans/glittery-sleeping-lemon.md`.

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

**Инкремент 2 — Календарь-polish:**
- [ ] B4. Жесты + density (@use-gesture, derived snap-grid)
- [ ] B5. Idle-gap + «Сейчас/Далее» + refetchInterval
- [ ] A4. Gap-score в slot-DTO
- [ ] C2. Портфолио-превью в меню услуг (FE)
- [ ] C3. Reviews «с фото» фильтр (FE)

**Инкремент 3 — Walk-in (отд. гейт):**
- [ ] A2. Walk-in create + find-or-create User + dup-lookup(scoped) + auto-promote + lastServiceId
- [ ] B6. Соло QuickAdd + tap-create + NL quick-add (chrono) + client-picker

**Инкремент 4 — Pair-chat (отд. дизайн+ревью):**
- [ ] A3. DirectChatThread + consent-гейт + inbox + quick-replies
- [ ] C1. «Записать»/«Написать» на карточке клиента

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
