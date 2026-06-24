# Qleex — Стратегия «лучшая платформа для мастеров» + аудит доводки до топ-уровня

> Создано 2026-06-20. Источник: два multi-agent ресёрч-воркфлоу (41 агент суммарно,
> ~3.1M токенов): (1) рыночное исследование RU+global рынка beauty-booking/CRM с веб-поиском
> и скорингом 26 фич; (2) аудит реального кода календаря и существующих фич в обоих репо
> (`Qleex` + `qleex-web`) против best-in-class (Fresha / GlossGenius / Mangomint / Boulevard /
> Cal.com / Notion Calendar / Motion). Все file:line-ссылки — точечные находки агентов;
> **перед реализацией перепроверять против текущего кода** (репо живёт).

---

## 0. TL;DR

**Как Qleex становится платформой, которую мастера выбирают:**

> **Бесплатный самоработающий CRM** (привлекает, снимает страх лок-ина) → **фискальный денежный рельс СБП+ФНС** (удерживает, и его иностранцы юридически не могут скопировать в РФ) → **RU-легальный AI** (категория, которой нет ни у кого: Claude/OpenAI в РФ заблокированы).

Три самых важных вывода:

1. **Не календарь сам по себе — а то, что он ДЕЛАЕТ за мастера.** Красивый календарь есть у всех. Киллер-фича — бесплатный CRM, который **сам возвращает клиентов** (бьёт в рану «70% теряются, потому что некому напомнить»). ~80% движка у нас **уже написано** — это упаковка за недели, не проект.

2. **Фича, которой нет ни у кого** — **депозит «по риску»** (предоплата только когда клиент статистически рискованный, а не слепой тумблер вкл/выкл как у DIKIDI/YCLIENTS). ~80% машинерии уже есть; нужен один policy-гейт + propensity-score.

3. **Огромный незанятый ROI — это не «строить», а «включить уже построенное».** Аудит нашёл целый слой фич, которые **написаны в бэкенде, но мертвы/выключены во фронте**: вложения в чат, фото в отзывах, shoppable-портфолио, движок gap-scoring, realtime-чат, кликабельная карточка клиента. См. §8.

Календарь сегодня — крепкий **B-**: отличные «кости» (адаптивный time-grid, статус-кодинг, overlap-математика, салонные мульти-колонки), но **read-mostly для соло-мастера** — drag-перенос и тап-по-слоту жёстко завязаны только на салон-владельца.

---

# ЧАСТЬ I — ЧТО ДОБАВИТЬ (рыночная стратегия)

## 1. Карта пробелов рынка (где слаб весь рынок — и РФ, и мир)

| Кластер | Как «решают» сейчас | Где дыра / ров Qleex |
|---|---|---|
| **No-show 10–30% + пустые «окна»** | тупой тумблер «предоплата вкл/выкл» (DIKIDI/YCLIENTS), ручной обзвон waitlist, дженерик-напоминания 24ч | никто в РФ не делает **депозит по риску**, авто-каскад gap-fill, yield-перестановку. У нас есть рельсы (СБП, ФНС НПД, waitlist, gist anti-double-book) |
| **Фискальный рельс (54-ФЗ + СБП) — ров, который иностранцы не перейдут** | — | любая «деньги-внутрь» фича (депозиты, чаевые, абонементы, рассрочка) гейтится 54-ФЗ + СБП; Fresha/Booksy/GlossGenius это юридически не могут. У нас СБП(T-Bank)+ФНС НПД уже сквозные → **вся категория = структурный ров, а не гонка фич** |
| **RU-легальный AI открыт настежь (Claude заблокирован = нет ни у кого)** | новые RU-игроки (MyAppoint, Lyxa) тонкие | кто первым даст YandexGPT/GigaChat tool-calling (PII в РФ, LLM оркестрирует API, не держит деньги/PII) — владеет категорией, которую incumbent не скопирует без ре-архитектуры |
| **Retention-автоматизация, которая работает сама («70% потеряно, т.к. некому напомнить»)** | ручные рассылки, которые мастер не делает; RU-тулы (Rubitime, Мой Профи, Enroller) шлют тупые напоминания | rebooking-at-checkout даёт 75%+ (GlossGenius). У нас есть весь comms-стек (Telegram ×10 open-rate, push, win-back email, quiet-hours) + данные CRM-каденса, но **нет активного движка** на поверхности |
| **Data ownership / анти-агрегатор как продукт, не лозунг** | лозунги «ваши клиенты — ваши» | глубочайший страх — лок-ин и переманивание клиентов (кейс DIKIDI×Яндекс.Карты; Profi.ru 30-50% комиссия). Контрактный no-poach + 1-клик экспорт + калькулятор экономии vs Profi — в РФ **не занято** |
| **Финтех-для-фрилансера (кэшфлоу, налог, финансирование) в beauty отсутствует** | «Мой налог» отдельно | instant-payout, auto-налог-set-aside, авансы — проверенные драйверы удержания, но **ни одна beauty-платформа их не имеет**. СБП-payout + ФНС НПД делают налог-копилку и instant-payout RU-жизнеспособными; авансы/рассрочка = регулируемый продукт (нужен МФО/банк-партнёр, defer) |
| **Supply-shaping из ride-hailing** | — | у Uber/Яндекс.Про есть demand-heatmap, квесты, лестницы стажа — **в beauty нет ни у кого**. У нас есть search+booking-данные для heatmap по категории и не-денежных квестов (search-boost/бейджи), обходящих все 3 RU-ограничения |
| **Операционный паритет (склад + зарплата)** | есть у YCLIENTS/DIKIDI/Sonline/1C | складской учёт (списание материалов + себестоимость) и авто-зарплата/комиссия — **у нас этого нет**, блокирует мульти-мастер/салон. Чистая бэкенд-логика на BookingCompleted-событиях |
| **Онбординг-трение + усталость от подписок как клин привлечения** | incumbent'ы вооружают switching cost (платные отделы «внедрения») + 80% неиспользуемых фич | проверенный хук (vc.ru-новичок): 5-мин setup без оплаты + 1-тап импорт данных + понятная all-in-one цена. Telegram-native HMAC identity у нас уже даёт zero-signup |
| **Эмоциональный/границ слой (мастер как человек, не кресло)** | — | выгорание/обесценивание — топ-причина бросить и профессию, и тул. Границы (выходной, анти-овербукинг), ценовой коуч, прогноз дохода — **никто не делает**. Чистая scheduling/analytics-логика |

## 2. 🎯 Киллер-фича (точка входа)

### «Qleex возвращает клиентов сам» — бесплатный CRM, который перезаписывает клиентов за тебя

**Почему именно это:**
- Бьёт в задокументированную рану «70% потеряно, потому что некому напомнить».
- **Бесплатно**, 0 ₽/сообщение (Telegram-бот, ×10 open-rate против SMS).
- Снижает barrier входа (5 минут, без оплаты) И даёт **немедленный ощутимый ROI** (вернувшиеся записи) — две вещи, которые реально двигают недоверчивого соло-мастера с YCLIENTS/DIKIDI.
- **~80% движка уже в проде** (`com.qleex.retention` + `com.qleex.clientnotes`).

**Как (без зависимости от платежей):** упаковать уже-готовые примитивы в одну именованную мастер-поверхность «Возврат клиентов»:
- панель «эти клиенты вот-вот уйдут» по сегментам + bulk-fire в один тап,
- quiet-hours-gated Telegram/Push (`NotificationDispatchService` + `ReminderScheduler` уже подключены),
- консервативный, attribution-windowed отчёт «вернули ₽X в этом месяце» (джойн `RetentionReminder` → последующие `COMPLETED` через analytics).

Нетто-новое: dashboard-эндпоинт + bulk-dispatch-врапер + recovered-revenue read-model. **Дни, не проект.** Бесплатный CRM — это дверь; денежный рельс — то, что заставляет остаться.

## 3. 💎 Фича, которой нет НИ У КОГО

### Депозит «по риску» — предоплата срабатывает только когда клиент реально рискованный

- Все конкуренты в РФ дают **плоский** тумблер. Никто не **градуирует по риску** — лояльную постоянную не пугаем, рискованного новичка страхуем.
- Считается детерминированным `NoShowRiskService` по истории клиента (кол-во no-show, lead-time, первый визит, день/час) — **без AI** (блокировка Claude не мешает).
- ~80% машинерии есть: двухстадийный hold СБП, `HoldExpiryScheduler` auto-capture/void, `resolveNoShowAction` форфейт, чек-on-capture, gift-card softening.
- Это **первая фича, которой НУЖЕН** рельс СБП+ФНС → форсирует рельс в прод и доказывает ров, в который Fresha/Booksy/GlossGenius юридически закрыты в РФ.
- ⚠️ Cold-start: у новичка-незнакомца нет истории. Решение: первому визиту — **маленький опциональный** депозит, не слепой blanket, которого мастера и бежали.

## 4. Ранжированный список 26 фич (взвешенный скор: привлечение×0.34 + уникальность×0.24 + RU×0.16 + реализуемость×0.14 + time-to-value×0.12)

| # | Вес | Фича | Категория | Новизна | Killer |
|---|---|---|---|---|---|
| 1 | 7.50 | Депозит по риску (no-show shield) | money | nobody-has | strong |
| 2 | 7.44 | AI-контент-студия VK/Telegram/Avito | marketing | differentiator | strong |
| 3 | 7.34 | Win-back радар «вот-вот уйдут» | crm | differentiator | nice |
| 4 | 7.32 | Анти-лок-ин: «ваши клиенты — ваши» + экспорт | distribution | differentiator | strong |
| 5 | 7.32 | Link-in-bio витрина мастера («Витрина Qleex») | distribution | nobody-has | strong |
| 6 | 7.24 | Налоговая копилка (auto-НПД set-aside) | fintech | nobody-has | strong |
| 7 | 7.20 | Ценовой коуч + прогноз дохода | money | nobody-has | strong |
| 8 | 7.16 | Абонементы к мастеру + smart dunning | money | nobody-has | strong |
| 9 | 6.88 | AI-ресепшен в Telegram (бронит из чата) | ai | nobody-has | strong |
| 10 | 6.88 | Demand heatmap «когда есть спрос» | marketing | nobody-has | nice |
| 11 | 6.86 | Складской учёт lite + истинная маржа | money | differentiator | strong |
| 12 | 6.84 | Авто-добивка окон из waitlist | calendar | differentiator | nice |
| 13 | 6.82 | Граница/анти-выгорание (выходной, лимит/день) | experience | nobody-has | nice |
| 14 | 6.66 | Instant-payout + лестница доверия по стажу | fintech | differentiator | strong |
| 15 | 6.64 | Предиктивная авто-перезапись на чек-ауте | crm | differentiator | nice |
| 16 | 6.56 | Yield-движок (перестановка FLEXIBLE-броней) | calendar | nobody-has | nice |
| 17 | 6.52 | Supply-квесты/миссии для мастеров | marketing | differentiator | nice |
| 18 | 6.50 | 1-тап импорт из YCLIENTS/DIKIDI/ежедневника | distribution | differentiator | strong |
| 19 | 6.42 | Память о клиенте: voice/tap-заметки авто-всплытие | crm | differentiator | nice |
| 20 | 6.24 | NL бизнес-аналитик по своим цифрам | ai | nobody-has | nice |
| 21 | 6.22 | Умное off-peak/last-minute ценообразование | money | differentiator | nice |
| 22 | 6.12 | NL scheduling-копилот в Mini App | ai | nobody-has | nice |
| 23 | 5.82 | Лестница уровней мастера («Уровни») | experience | differentiator | nice |
| 24 | 5.78 | Add-ons при записи + ритейл-апселл | money | table-stakes | nice |
| 25 | 5.56 | QR/СБП-чаевые мастеру, фискально-корректно | money | table-stakes | nice |
| 26 | 4.08 | Авто-зарплата/комиссия для салонов | money | table-stakes | weak |

## 5. Тиры

### Tier 1 — делаем сейчас, без денежного рельса (чистая упаковка готовых движков)
| Фича | Хук | Объём |
|---|---|---|
| **«Возврат клиентов»** (win-back радар + карточка перезаписи на чек-ауте, #3+#15) | возвращает незаметно утекающие деньги | ~80% готово; нужен dashboard-эндпоинт + bulk-fire + recovered-revenue |
| **Авто-добивка окон** из waitlist (#12) | отменённый слот → оплаченное время на автопилоте | движок live; нужны ранжирование по лояльности + one-tap claim + метрика |
| **Граница/анти-выгорание** (#13) | относимся как к человеку | 1 миграция, поля в `MasterProfile` + предикаты в `SlotEngine` |
| **Складской учёт → истинная маржа** (#11) | знать себестоимость = ценовая уверенность; паритет с YCLIENTS/1C | подписка на `BookingCompleted`, BOM-таблицы, rollup в аналитику |

### Tier 2 — дифференциаторы (гейт: payments/ФНС go-live)
- **Депозит по риску (#1)** — заголовок денежного рельса (см. §3).
- **Налоговая копилка, безопасная половина (#6)**: живой НПД-расчёт + «заплати до 25-го» + потолок 2.4М + месячный P&L в Telegram. *Только отображаемый резерв, не кастоди (иначе e-money лицензия).*
- **AI-контент-студия (#2)** — первое RU-легальное AI-внедрение (write-only подписи + QR-диплинк, без записи в календарь/деньги).
- **Абонементы (#8)** — MRR-сглаживание для топов; самое сложное (рекуррент T-Bank + чек 54-ФЗ) **уже built**. Opt-in малой когорте, не broad.

### Tier 3 — moonshots
- **AI-ресепшен Telegram (#9)** — только как **supervised draft** (AI предлагает, мастер подтверждает в 1 тап). LLM, правый в 95%, = машина для 5% репутационного ущерба, если пишет в живой календарь.
- **Instant-payout (#14)** — гейт: реальный `TBankPayoutProvider` (сейчас `StubPayoutProvider`); «мгновенно» структурно конфликтует с 24ч settlement-hold → лестница доверия = risk-control.
- **Demand heatmap (#10) / квесты (#17)** — **отложить до ликвидности**: на тонком рынке карта показывает пустоту и роняет доверие. Сначала booking-side «ваши лучшие часы».

#### Финмодуль — прогноз и AI (отложено на потом, после ядра финмодуля; план `~/.claude/plans/pure-seeking-pudding.md`)
> Вынесено из плана финмодуля мастера (доход→себестоимость→чистая прибыль) как far-horizon. Делать ПОСЛЕ ядра (доход payment-независимый, склад, P&L, ЗП). Зависит от ликвидности данных (нужна история).
- **Прогноз спроса** (demand forecast) — на истории записей: загрузка по дням/часам, сезонность, «пустые окна» на 2–4 недели вперёд. Сначала детерминированно (скользящее среднее/тренд), без ML.
- **AI-инсайты по финансам** («какая услуга прибыльна», «подними цену X», «закупи Y») — только RU-легальная модель **YandexGPT / GigaChat** (Claude/OpenAI в РФ недоступны); PII не покидает РФ (152-ФЗ).
- **Авто-цели/таргеты с AI-подсказкой** (рекомендованная цель дохода на месяц).
- **Прогнозный cash-flow** (ожидаемый доход из CONFIRMED-броней вперёд).

## 6. Последовательность (2-3 параллельных трека)

- **Трек A (сейчас, 0 зависимости от платежей):** «Возврат клиентов» → авто-добивка окон → граница → маржа. Создаёт ощутимый ROI и историю привлечения **пока рельс СБП+ФНС провижинится**.
- **Трек B (как только `app.payments.enabled` + реальный T-Bank-провайдер + ФНС-серт живые):** депозиты по риску ПЕРВЫМИ (форсируют рельс) → чаевые → налог-копилка → абонементы.
- **Трек C (AI):** контент-студия первой (низкий риск, без записи в календарь/деньги) — вводит единственную новую зависимость (клиент YandexGPT/GigaChat), которая потом разблокирует AI-ресепшен и voice-заметки.

## 7. RU-ограничения — учтены

1. **Claude заблокирован** → весь Трек A и депозит — детерминированные эвристики **без LLM** (иммунны); где AI нужен — YandexGPT/GigaChat, PII не покидает РФ, LLM только оркестрирует API, не держит деньги/PII.
2. **Apple/Google Pay не работают** → всё «деньги-внутрь» по СБП (T-Bank), уже сквозной; для абонементов реальный риск = churn сохранённых карт без токенизации.
3. **54-ФЗ фискализация** = жёсткий гейт Трека B; каждая денежная нога получает чек-on-capture + refund-чек; налог-копилка остаётся **отображаемым резервом** (не кастоди).

> ⚠️ Факты о коде (`app.payments.enabled=false` by default, payout=`StubPayoutProvider`, ФНС-серт ещё не выдан) вычитаны агентами из репо — совпадает с памятью проекта, но **перед стартом Трека B перепроверить вживую**.

---

# ЧАСТЬ II — ЧТО ДОДЕЛАТЬ ДО ТОП-УРОВНЯ (аудит существующего кода)

## 8. ⚡ Уже построено, но мёртвое/выключено (самый высокий ROI — включить, не строить)

Аудит нашёл целый слой готового бэкенда без фронта/за флагом. Это **дни работы за огромный эффект**:

| Что | Состояние | Фикс |
|---|---|---|
| **Карточка клиента (4-таба CRM)** | `ClientCardSheet` импортится только из `BookingDetailSheet`; на строках списка клиентов **нет onClick** | добавить onClick на `ClientCard`/`SalonClientCard` → разблокирует весь CRM-клин |
| **Вложения-картинки в чат** | бэкенд готов (`SendChatMessageDto.attachmentObjectKey`), `ChatSheet` шлёт только текст | image-picker + рендер в `ChatBubble` + lightbox |
| **Фото в отзывах** | бэкенд `MAX_REVIEW_PHOTOS=5`, `ReviewForm` постит только `{rating,text}` | мульти-аплоадер через `/reviews/upload-url` + thumbnail-strip. *Before/after-фото — сильнейший social proof в beauty* |
| **Shoppable-портфолио** | `AddPortfolioPhotoDto.serviceId` есть, редактор его не шлёт | привязать фото→услуга → тап по фото преселектит услугу в `BookingSheet` |
| **Gap-scoring движок** | `SlotScoring.computeGapScore/computeFinalScore` — **ноль вызовов**, `gapScore` хардкод 50 | прокинуть в scored-slot DTO → активирует оплаченный движок рекомендаций |
| **Realtime-чат** | построен, но тёмный за `app.chat.realtime.enabled=false` → лаг поллинга 5-30с vs Telegram-native | проверить nginx `/ws` upgrade, флипнуть флаг |
| **Combo-записи (мульти-услуга)** | `CreateBookingDto.additionalServiceIds/additionalVariantIds` поддержаны, в соло `BookingSheet` недоступны | добавить «Добавить услугу» — **ноль бэкенд-работы** |
| **NextSlotService** | существует, не используется в booking-флоу | пин «Ближайшее свободное» в выборе слота |

## 9. Календарь — вердикт

> **B-.** Хорошо инженерно сделанный плотный time-grid: статус/бейдж-кодинг, корректная overlap-математика, auto-scroll-to-now + now-line, workload %-чипы, реальная мульти-ресурс салонная вью с drag-reassign. **Но это read-mostly календарь для своего ГЛАВНОГО пользователя — соло-мастера в Telegram Mini App**, потому что две table-stakes-интеракции (drag-перенос и тап-по-пустому-слоту) жёстко завязаны только на салон-владельца. «Кости» топ-уровневые; поверхность, которую мастер трогает каждый день, — mid-tier.

**Конкретные точки (file:line — перепроверить):**
- `DndContext` живёт только в `CalendarSalonDayView.tsx`; соло `CalendarDayView`/`Calendar3DayView`/`CalendarWeekView` рендерят `isDraggable=false`.
- `QuickAddBookingSheet` обёрнут в `isSalonOwner && profile?.id` (`page.tsx:257`); соло `CalendarDayView` без `onSlotClick` (`page.tsx:214`) — снапнутое время слота **вычисляется и выбрасывается** (`CalendarDayView.tsx:144-160`).
- `useRescheduleBooking` (`useBookings.ts:292`) — только `onSuccess`/invalidate, без `onMutate` (хотя confirm/arrive/complete имеют оптимизм на `:67/112/158`) → блок снапается назад, потом прыгает.
- Нет live-refresh (5-мин staleTime + window-focus only, без `refetchInterval`/ws/SSE), нет Undo, нет density/zoom (`HOUR_HEIGHT_PX` хардкод 60), нет mobile swipe/pinch, нет визуализации gap-окон, нет ⌘K.

## 10. Планка «бест-ин-класс» (что должно быть, чтобы назвать календарь топовым)

1. Drag-перенос на ГЛАВНОЙ поверхности (соло day/3-day/week), snap 5-15 мин — одна жестом, а не 3-шаговый `RescheduleSheet`.
2. **Оптимистичный move**: блок следует за пальцем и остаётся на месте мгновенно; сеть — за Undo-affordance; сервер сверяет после. Никаких snap-back-then-jump.
3. Тап-по-пустому-слоту реально создаёт запись из **любой** вью, с прероллнутым временем и ghost-превью на сетке.
4. Real-time предотвращение конфликта **на жесте** (красная «occupied»-тень, отказ дропа) — не post-save 409-тост.
5. Пин-строка «Сейчас / Далее» с in-progress (elapsed/overdue) и следующей записью.
6. Density/zoom: pinch на мобиле + desktop-тогл (нет хардкод 60px).
7. Полный mobile-жест-вокабуляр в Mini App: горизонт-swipe между днями, long-press drag с хаптиком, long-press-peek для inline confirm/arrive/complete.
8. Визуализация idle-окон (бронируемые дыры с длительностью + tap-to-fill / offer-to-waitlist) + intelligent-waitlist loop.
9. Keyboard speed + ⌘K-палитра (T=today, D/W/M, N=new, find-client).
10. Block-edge resize (менять длительность на месте) + серверный move-эндпоинт, не триггерящий refund/recharge и не сжигающий reschedule-cap.
11. Sub-16ms local-first feel: оптимистично всё, keepPreviousData + skeleton-grid, near-real-time refresh.
12. **Не регрессировать существующие сильные стороны:** auto-scroll-to-now + now-line, 4-tier адаптивная плотность блоков, CLIENT_ARRIVED elapsed-timer pulse, салонные мульти-колонки с drag-reassign + unassigned, workload %-чипы, rich badge-система (risk/payment/chat/intake), reschedule-suggestions.

## 11. Календарь — upgrade-лист (приоритизировано)

| Апгрейд | Impact | Effort | Суть / файлы |
|---|---|---|---|
| **Drag-перенос для соло** (day/3-day/week) | high | L | портировать `@dnd-kit` из `CalendarSalonDayView` в соло-вью + бэкенд `POST /bookings/{id}/move` (in-place, без cancel+recreate, без payment-reconcile, без сжигания MAX_RESCHEDULES) |
| **Оптимистичный reschedule + Undo** | high | M | `onMutate` в `useRescheduleBooking`: cancelQueries → snapshot → patch cache → rollback onError; 5с «Отменить» на тосте |
| **Тап-по-слоту создаёт запись на ВСЕХ вью** | high | M | `onSlotClick` на соло `CalendarDayView` + разгейтить `QuickAddBookingSheet` от `isSalonOwner` |
| **Пин-строка «Сейчас / Далее»** | high | M | данные уже на `CalendarBlock` (elapsedMinutes/isOverdue) — highest-leverage mobile add |
| **Pinch-zoom + density-тогл** | high | L | `HOUR_HEIGHT_PX` → state (compact 40 / normal 60 / comfortable 80), персист |
| **Горизонт-swipe между днями** | high | M | gesture-handler (нет gesture-lib; `use-gesture`=0) — table-stakes mobile |
| **Real-time conflict при drag** | high | M | красная «occupied»-тень + отказ дропа через move dry-run, вместо post-409 тоста |
| **Near-real-time refresh** | high | M | `refetchInterval ~60s` (пауза при hidden) или invalidate по notification-каналу |
| **Idle-gap highlighting + tap-to-fill** | high | M | `computeFreeWindows()` → «свободно 45 мин»-чипы, tap создаёт запись; «next free» в `CalendarDaySummary` |
| **Mobile inline quick-actions (long-press peek)** | high | M | портировать desktop `CalendarBlockPreview` в long-press bottom-sheet + хаптик |
| **⌘K + keyboard (T/D/W/N/Esc)** | medium | M | cmdk/kbar (нет в репо) + шорткаты сверх ←/→ |
| **Block-edge resize длительности** | medium | L | drag-handle на нижней грани → in-place update через move-эндпоинт |
| **Per-day occupancy heat в week/3-day** | medium | M | расширить `Загрузка %` из `CalendarDaySummary` в заголовки недели — сканировать пустой день |
| **Кликабельный overflow «+N» + keepPreviousData** | medium | S | `CalendarOverflowBadge` → кнопка (сейчас скрывает реальные брони >4 колонок); `placeholderData: keepPreviousData` |

## 12. Бенчмарк-паттерны (кто как делает — для калибровки)

- **Drag-перенос на главной вью** — Mangomint/Boulevard/Fresha/GlossGenius/Vagaro/Google/Notion Calendar. Перенос — самое частое действие; Mangomint продаёт drag-drop как то, что делает перенос «genuinely effortless».
- **Оптимистичный move + Undo** — Superhuman/Notion Calendar/Cron/Motion/Google.
- **NL quick-add** («Маникюр Аня завтра 14:00») — Notion Calendar/Cron/Fantastical/Motion. Для нас: YandexGPT/GigaChat или детерминированный regex-парсер (time+service+name) покрывает 80%.
- **⌘K + Vim-keys** — Cron/Notion Calendar/Superhuman/Cal.com («as fast as editing text in Vim»).
- **Pinch-zoom плотности** — Vagaro (специально, чтобы короткие услуги были tap-able), Google/Fantastical.
- **Idle-gap визуализация** — Mangomint (gap-aware)/Boulevard/Fresha: «у вас дыра 45 мин в 13:00» = превратить мёртвое время в выручку.
- **Intelligent waitlist** — Mangomint авто-матчит отмену с waitlist-клиентом.
- **«Now/Next» surfacing** — Motion/Sunsama/Square «up next».
- **Conflict-prevention на жесте** — Cal.com/Acuity/Mangomint (single source of truth, отказ дропа).
- **Mobile-жесты** — GlossGenius/Fresha/Goldie «excellent mobile-first».
- **Сильные стороны Qleex, которые НЕ регрессировать** (best-in-class-adjacent уже): auto-scroll-to-now+now-line, статус-кодинг с left-border+dot, 4-tier адаптивность, workload %-чипы, салонные мульти-колонки, reschedule-suggestions (`RescheduleSuggestionService`).

## 13. Per-feature polish (грейды + топ-апгрейды)

### Backend scheduling-движок — **B-**
- **Нет master-инициированного move** — reschedule client-only (`RescheduleCommandService.kt:100` бросает если `booking.client.id != user.id`), тяжёлый cancel+recreate с payment-reconcile + MAX_RESCHEDULES-cap; единственный master-side move = `/assign-master`.
- **Gap-scoring мёртв** (см. §8).
- Нет multi-day batch для одного мастера (week-grid = 7 round-trips); buffer-gap не race-safe (GIST отклоняет только настоящий overlap); granularity хардкод 15 мин.
- **Апгрейды:** `POST /bookings/{id}/move` (MASTER-only, dry-run); прокинуть real gap-scores в slot-DTO + ранжировать suggestions по `computeFinalScore`; `getAvailableSlotsForRange()` + per-day free-counts для month-picker.

### Schedule-editor + booking-флоу — **C+**
- Настройка недели = ~15 тапов (`ScheduleWeeklyEditor` без copy-to-all/apply-Mon-Fri/shift-пресетов).
- Booking = 4-6 экранов; date и slot искусственно разделены; `BookingStepDate` авто-advance через 150мс setTimeout (бьётся с быстрыми тапами); slot-grid плоский без Утро/День/Вечер и без «Ближайшее».
- Мульти-услуга невозможна в соло `BookingSheet` (хотя бэкенд поддерживает — см. §8).
- **Апгрейды:** bulk-apply/copy-day + смарт-дефолт часов (cut ~15→2-3 тапа); слить date+slot в один экран (14-дневная availability-strip + Утро/День/Вечер + пин «Ближайшее свободное») + разгейтить мульти-услугу; унифицировать schedule-страницу в табы Часы/Перерывы/Отпуск + `FULLY_BOOKED`-статус дня.

### Client CRM / карточка клиента — **C**
- Карточки в списке **не кликабельны** (см. §8) — самый большой gap.
- Сегмент-фильтр + SPEND_DESC/RATING_DESC сорт применяются **в памяти ПОСЛЕ пагинации** → «топ-спендеры»/«давно не были» ранжируют только текущую 20-строчную страницу = **врут**.
- Список COMPLETED-only (`BookingRepository.kt:274/281`) → новые/предстоящие клиенты не появляются, нельзя предзагрузить аллергию; поиск только по имени (Telegram-клиенты безымянны → поиск по телефону невозможен).
- **Апгрейды:** onClick на строку → card-sheet; сегмент/сорт/поиск в SQL + поиск по телефону (join `UserAuthIdentity`) + fallback «Клиент …1234»; quick-actions «Записать»/«Написать» на `PredictedRebookingCard`; включить не-COMPLETED клиентов; no-show count/cancellation-rate + spend-sparkline.
- ⚠️ **Баг:** `ClientCardOverviewTab` + `ClientCardNotesTab` оба автосейвят одно поле независимыми 1500мс-таймерами → clobber. Унифицировать в одно поле аллергии/противопоказаний вверху карточки.

### Comms (чат + уведомления) & отзывы — **B-**
- Вложения в чат + фото в отзывах + realtime — построены, невидимы/выключены (см. §8).
- `CHAT_MESSAGE` inbox-строки имеют `entityType=BOOKING` → тап открывает booking-detail, не диалог.
- Нет quick-replies; master reviews-дашборд не рендерит `getReviewSummary` (avg/распределение/reply-rate), нет фильтров unanswered/low-star; публичный `/reviews` показывает **выдуманные** testimonials как реальные.
- **Апгрейды:** включить вложения чата + фото отзывов; добавить `CHAT` NotificationEntityType → диплинк в диалог + флипнуть realtime + canned-response чипы; реальный reviews-дашборд + cadence (+48ч follow-up, ≤3★ private offramp) + заменить выдуманные testimonials реальным APPROVED-фидом.

### Profile/портфолио + публичный профиль + аналитика — **B-**
- В соло-аналитике **НЕТ no-show и occupancy** (хотя в салонном дашборде есть) — две метрики, сильнее всего связанные с потерей дохода, скрыты от главного пользователя.
- Shoppable-портфолио мёртво (см. §8).
- Peak-times — сырые counts без actionable-рамки; нет captions/before-after/видео; нет per-service deposit-поля; profile-editor — ~600-строчный монолит full-replace.
- **Апгрейды:** добавить occupancy + no-show в соло-аналитику (KPI-плитки + «период vs прошлый»); активировать shoppable-портфолио + before/after-слайдер на `/m/[slug]`; превратить peak-times в «заполни окна»-чипы (→ `/master/promote`) + per-service `depositPercent` (за SBP-флагом).

## 14. Quick wins (S-effort, high felt impact — брать первыми)

1. `onMutate` оптимизм в `useRescheduleBooking` — блок следует за пальцем, не снапается назад/прыгает (несколько строк по образцу confirm/arrive/complete уже в файле).
2. 5с «Отменить» (Undo) на тостах move/cancel.
3. `onSlotClick` на соло `CalendarDayView` + разгейтить `QuickAddBookingSheet` (снапнутое время уже считается и выбрасывается).
4. `CalendarOverflowBadge` → кнопка с листом скрытых броней (>4 колонок — сейчас недостижимы, trust-bug).
5. `placeholderData: keepPreviousData` на calendar-queries — не мигать full-page спиннером при смене недели.
6. `onClick` на `ClientCard`/`SalonClientCard` → открыть `ClientCardSheet` (один хендлер разблокирует весь 4-таб CRM).
7. Унифицировать дубль-редактор аллергии (clobber-баг двух таймеров) в одно поле вверху карточки.
8. Прокинуть мёртвый `SlotScoring.computeGapScore` в slot-DTO (заменить хардкод 50).
9. Шорткаты T=today, D/W/M, N=new, Esc=close.
10. Per-day empty-state CTA «Записей нет — нажмите, чтобы добавить» в working-band.
11. Кликабельные birthday-строки + проводка `ClientNote.lastBirthdayGreetingYear` (кого уже поздравили).
12. Кнопки «Добавить в календарь» (.ics/Google) + «Как добраться» (map) в `BookingStepDone` (дешёвый no-show-reducer).
13. Смарт-дефолт часов при включении дня недели (seed из самого частого дня, не хардкод 09:00-18:00).
14. Рендер `getReviewSummary` (avg, 1-5 распределение, reply-rate) на `/master/reviews`.
15. Строка «период vs прошлый» над KPI-сеткой из дельт, уже на проводе («За 30 дней: +12% записей, 84 000 ₽, загрузка 61%, неявки 4%»).

## 15. Bigger bets (сделать категорию реально best-in-class)

1. **Соло drag-перенос как first-class движок** (не порт): соло-вью в `DndContext` + бэкенд `/bookings/{id}/move` с dry-run, переиспользуя `assertBookable(excludeBookingId=self)` + `BookingConstraintHelper`.
2. **Local-first слой по всему календарю**: оптимизм везде + real-time conflict-shadow + Undo + keepPreviousData + visibility-paused refetch / notification-invalidate. Цель — sub-16ms «Superhuman speed».
3. **Gap-fill revenue loop end-to-end**: `computeFreeWindows` + проводка мёртвого `SlotScoring` + gap-чипы tap-to-fill + закрыть intelligent-waitlist loop (отмена → offer waitlist-клиенту).
4. **Density + mobile-gesture overhaul** для Mini App: state-driven `HOUR_HEIGHT_PX` + pinch + horizontal swipe + long-press peek + haptic drag.
5. **CRM-активация как клин**: кликабельные строки → rich card; сегмент/сорт/поиск в SQL; поиск по телефону + name-fallback; включить upcoming-клиентов; quick-actions Rebook/Message.
6. **Shoppable-портфолио + before/after** как конверсионный движок публичного профиля (before/after — сильнейший актив в beauty).
7. **Booking-funnel collapse + мульти-услуга**: слить date+slot, пин «Ближайшее свободное» (`NextSlotService`), разгейтить combo-записи (ноль бэкенда), `FULLY_BOOKED`-статус.
8. **Comms feature-activation sweep**: вложения чата + фото отзывов + чат-диплинк + realtime + quick-reply-шаблоны.

---

# ЧАСТЬ III — ОБЪЕДИНЁННЫЙ ВЫВОД

**Что бьётся вместе.** Стратегия (Часть I) и polish (Часть II) усиливают друг друга: киллер-фича «Возврат клиентов» опирается на CRM, который polish-аудит велит **сначала разблокировать** (кликабельная карточка, SQL-сегменты, quick-actions). Депозит по риску (§3) опирается на per-service-deposit-поле из §13. Авто-добивка окон (Tier 1) = тот же gap-fill loop, что и bigger-bet #3.

**Рекомендованный первый спринт (всё без денежного рельса, максимум felt-ROI/усилие):**
1. Quick wins #1-#8 (оптимизм, Undo, тап-по-слоту, кликабельный CRM, gap-score, overflow) — **дни**.
2. Соло drag-перенос + `/bookings/{id}/move` (bigger-bet #1) — превращает календарь из read-mostly в интерактивный для 90% пользователей.
3. Упаковка «Возврат клиентов» (киллер-фича) на разблокированном CRM.
4. Включить мёртвый слой (§8): вложения чата, фото отзывов, shoppable-портфолио, realtime, combo-записи.

Это даёт: лучший-в-классе календарь + бесплатный самоработающий CRM + видимый ROI — **до того, как пройдёт хоть один платёж**, пока рельс СБП+ФНС готовится к Треку B.

---

## Приложение — методология

- **Воркфлоу 1** (рыночная стратегия): 33 агента, ~2.0M токенов, 5 параллельных направлений (RU-инкумбенты, global-фронтир, боли мастеров, кросс-индустрия, экономика мастера; AI-направление по запросу убрано) → синтез 26 кандидатов → adversarial-скоринг каждого (attraction×diff×feasibility×RU×TTV + риск-чек) → финальная стратегия. Источники: YCLIENTS/Altegio, DIKIDI, Yplaces, Arnica, Sonline, 1C; Fresha, Booksy, GlossGenius, Mangomint, Boulevard, Vagaro, Squire, Phorest; Reddit/VK/Telegram/vc.ru; Uber/Яндекс.Про, Calendly/Cameo/Linktree, T-Bank/Revolut, Shopify.
- **Воркфлоу 2** (polish-аудит): 8 агентов, ~1.1M токенов, чтение реального кода обоих репо (301 tool-use, file:line-цитаты) + веб-бенчмарк топ-календарей (Cal.com, Notion Calendar/Cron, Motion, Sunsama, Google/Fantastical, Superhuman).
- Все file:line — точечные находки на 2026-06-20; **репо живёт → перепроверять перед реализацией**.
