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

`[░░░░░░░░░░] 0% (0/N)` — детализировать перед стартом

- [ ] BE `POST /app/bookings/{id}/move` (in-place, MASTER-only, dry-run)
- [ ] Соло walk-in create (master-initiated + client-ref + lead-time bypass) + соло QuickAdd + onSlotClick
- [ ] Порт drag в соло-вью (createSnapModifier + DragOverlay + overlap-ghost)
- [ ] Жесты (@use-gesture: swipe/long-press/pinch/density)
- [ ] Idle-gap highlight + tap-to-fill; строка «Сейчас/Далее»; refetchInterval
- [ ] Quick-add chrono-node(ru) + preview-чип
- [ ] Прокинуть SlotScoring.computeGapScore в slot-DTO
- [ ] Портфолио-превью в меню услуг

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
