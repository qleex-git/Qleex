# Auth-consent design — 156-ФЗ research & competitor scan

**Date:** 2026-05-24
**Author:** Engineering (web-research + repo audit)
**Status:** Phase 0 deliverable for `Slim consent UX + full legal audit closure` plan
**Sign-off required from:** DPO / Legal counsel (placeholder section below)

---

## TL;DR

- **156-ФЗ от 24.06.2025** (вступил 1 сент 2025) добавил в 152-ФЗ ст.9
  требование оформлять ПДн-согласие **отдельным документом** от любых
  иных документов которые подписывает субъект. Штрафы 300-700k₽ юрлицу,
  до 1.5M за повторные.
- **Browse-wrap микрокопия** «Нажимая X, вы соглашаетесь...» больше не
  признаётся Roskomnadzor + ФАС как валидное ПДн-согласие — её можно
  оставлять только как уведомление об ознакомлении, не как акт согласия.
- **3-checkbox honest** UX shape выбран как defensible под 156-ФЗ:
  combined T&C+Privacy + separate PD-consent + separate Age-declaration
  + optional marketing + mandatory DOB input.
- **Server-side `isAdult`** обязателен как fail-closed валидация —
  client-side check защищает только UX, не auth.
- Все 9 наших legal-документов соответствуют 156-ФЗ за исключением
  3 gaps описанных ниже (CRITICAL: identifier microcopy, RANKING_POLICY
  backend; HIGH: 38-ФЗ cross-ref в Terms).

---

## 1. Legal landscape 2026

### 1.1 156-ФЗ от 24.06.2025 — операативный текст

156-ФЗ изменил 152-ФЗ ст.9 ч.4 (новая редакция, вступила в силу 1 сент 2025):

> «Согласие на обработку персональных данных оформляется отдельно от
> иных информации и (или) документов, которые подтверждает и (или)
> подписывает субъект персональных данных».

Дополнительно (per КонтурЭкстерн + Гарант):
- Согласие должно быть **информированным, добровольным, отзываемым**
- Указываются: **цели, объём данных, сроки, получатели**
- Несколько разных согласий **нельзя объединять** в один документ
- **Молчание или бездействие** не считается согласием
- Pre-checked боксы **запрещены** — только активный action

**Штрафы (актуально на 2026):**
- Отсутствие/невалидное согласие: 300-700k₽ юрлицу, 100k₽ ИП (ст. 13.11 КоАП)
- Повторное нарушение: до 1.5M₽
- Утечка ПДн: 3-5M₽
- Неуведомление RKN об обработке: 300k₽
- Roskomnadzor с 2025 запустил автоматическое сканирование сайтов (AI,
  24/7, без предупреждения) — pre-checked + browse-wrap микрокопия
  ловятся scanner'ом.

### 1.2 152-ФЗ ст.9 — что должно быть в ПДн-согласии

Обязательные элементы (ч.4):
1. ФИО, адрес субъекта
2. Наименование, адрес оператора
3. Цель обработки
4. Перечень ПДн
5. Перечень действий с ПДн
6. Срок действия согласия
7. Способ отзыва согласия

Наш `/legal/pd-consent` страница содержит все 7 пунктов — ✅.

### 1.3 38-ФЗ ст.18 — маркетинговые рассылки

- Strict opt-in: «Распространение рекламы по сетям электросвязи… допускается
  только при условии предварительного согласия абонента»
- **Отдельное** согласие от ПДн-consent (per 156-ФЗ separate-document rule)
- Отзыв в один клик через unsubscribe-link
- Per-нарушение штраф: 100-500k₽ за каждое SMS/звонок/письмо (ФАС
  enforcement, 75% дел заканчиваются штрафом per profdelo.com)

### 1.4 289-ФЗ — Платформенная экономика (вступает 1 окт 2026)

- ст.10 — обязательная публикация **алгоритмов ранжирования** (Ranking Policy)
- ст.13 — порядок рассмотрения **жалоб и споров** (Dispute Procedure)
- 30-дневный pre-notice об изменениях
- Запрет дискриминации по полу, возрасту, национальности, оплате
- Раскрытие paid promotion (если есть)

Наши `/legal/ranking-policy` + `/legal/dispute-procedure` front-dated
2026-10-01 — ✅ по содержанию, но **отсутствуют в backend enum/seed**
— см. CRITICAL gap #2 ниже.

### 1.5 149-ФЗ ст.10 — обязательное раскрытие оператора

- Наименование (полное юр.лица)
- ИНН + ОГРН
- Адрес
- Email / телефон
- ФИО ответственного за обработку ПДн

Сейчас наш LegalFooter показывает placeholder до регистрации ООО — это
acceptable per 149-ФЗ (operators в формировании), но **MUST be live до
public launch**.

---

## 2. Competitor scan — RU SaaS signup patterns 2026

### 2.1 DIKIDI (direct competitor — beauty booking)

**Источник:** https://support.dikidi.net/ru/knowledge-bases/4/articles/1318-soglasiya-na-obrabotku-personalnyih-dannyih-i-rassyilok

**Pattern:**
- 2 checkbox при первой online-записи:
  1. «Даю свое согласие на обработку моих персональных данных» (mandatory)
  2. «Согласен на получение информационно-рекламной рассылки» (optional)
- Сохраняется в профиле клиента — при следующих записях НЕ показывается
- Без mandatory checkbox запись не завершить
- DOB не упомянут в первичном flow (может быть в profile)

**Вывод:** 2-checkbox — индустриальный минимум для booking-platform.
T&C/Privacy не выделены в отдельный checkbox (имплицитно через службу
поддержки / footer-disclosure / browse-wrap уведомление).

### 2.2 Profi.ru (services marketplace)

**Источник:** https://profi.ru/registration/ (текущий live)

**Pattern:**
- Phone-only первый экран
- Кнопка «Продолжить»
- Микрокопия: «Отправим СМС с кодом подтверждения. Присылать рекламу не
  будем.»
- Нет видимых checkbox на identifier-step
- T&C/Privacy ссылки и checkbox видимо появляются после OTP (не
  подтверждено скриншотом, но по архитектуре регистрации)

**Вывод:** Profi.ru отделяет identifier-flow от consent-flow максимально —
наш аналог уже это делает (two-stage registration shipped в 0627f28).

### 2.3 Yandex

**Источник:** yandex.ru/registration; описано в web-research

**Pattern:**
- DOB field в форме регистрации
- 1 объединённый checkbox: «Я принимаю Условия и Политику конфиденциальности и
  даю согласие на обработку ПДн»
- T&C+Privacy+PD все в одном чекбоксе

**Риск:** Bundling 3 разных acceptance в одну галку — Yandex имеет
in-house counsel + ресурсы защищать такую конструкцию. **Маленькие
сервисы не должны копировать** — высокий риск штрафа при сканировании
RKN.

### 2.4 Tinkoff / Сбер / VK

Web-research не дал точных скриншотов 2026 года. Описание из юридической
литературы:
- Tinkoff: identifier (phone) → ID-check через banking infra → minimal
  consent UX (оптимизирован под банковский регистр оператора)
- Сбер: SberID (similar to Yandex single-checkbox pattern)
- VK: VK ID, multi-step, разделённое consent

Качество данных недостаточно для уверенных выводов — рекомендуется
manual screenshot capture для DPO sign-off.

### 2.5 Ozon / Wildberries (marketplaces)

**Источник:** docs.ozon.ru; ozwb.ru; selsup.ru

**Pattern Ozon:**
- Phone-OTP сначала
- Profile-fields (ФИО, DOB, gender, email) собираются ПОСЛЕ регистрации
  при первом нужном использовании
- VK ID integration — при регистрации через VK получают: ФИО, DOB,
  email, phone, dateConfirmed автоматически
- DOB **опционально** до 2026-04-01; теперь **обязательно** для возрастных
  товаров (энергетики) через двухэтапный Digital ID в MAX

**Pattern Wildberries:**
- Phone-OTP first
- Профиль минимальный, DOB опционально

**Вывод:** marketplaces используют lazy collection — DOB не на регистрации.
Для booking-platform с услугами 18+ (косметология, татуаж) более защищённый
вариант — собрать DOB на регистрации.

### 2.6 Industry summary

| Сервис | Checkboxes mandatory | DOB на registration | Marketing opt-in |
|---|---|---|---|
| DIKIDI | 1 (PD) | нет | отдельный optional |
| Profi.ru | (после OTP, не виден без потока) | unknown | (микрокопия «рекламы не будет») |
| Yandex | 1 (combined T&C+Privacy+PD — risky) | да | settings/subscriptions |
| Ozon | 0 (phone only) | optional до 2026, mandatory для 18+ товаров | settings |
| WB | 0 (phone only) | optional | settings |
| Tinkoff/Сбер/VK | varies, integrated с banking ID | varies | через ID provider |

**Conclusion для Qleex:** наш 3-checkbox honest design — между DIKIDI
(1 mandatory) и пре-156-ФЗ нормой (4-5 mandatory). Защищён от browse-wrap
deprecation, не bundlit разные consents, собирает DOB обязательно
(нужно для услуг 18+ + аналитики).

---

## 3. Contrast — EU/US patterns (для понимания philosophical разницы)

| Сервис | Pattern |
|---|---|
| Stripe | "Account creation incorporated into authorization flow" — ToS captured at signup completion via single click + comprehensive ToS link |
| Shopify | Email + single ToS checkbox + DOB optional |
| GitHub | Sign-up = implicit ToS line + explicit account creation checkbox |
| Vercel | Single click acceptance with footer ToS disclosure |

Common EU/US pattern: **single combined acceptance** через click button.
GDPR требует per-purpose checkbox set, но реальная имплементация —
single combined click + микрокопия. RU после 156-ФЗ ужесточилась.

---

## 4. Recommendation для Qleex (slim 3-checkbox honest)

```
[Создание аккаунта]
Расскажите немного о себе

  ☐ Я принимаю Условия использования* и Политику конфиденциальности*
                                                          [Подробнее →]
  ☐ Я даю согласие на обработку персональных данных*      [Подробнее →]
  ☐ Мне 18 лет и я дееспособное лицо*

  📅 Дата рождения *                          [DD.MM.YYYY ▼]
                                              ⓘ Регистрация с 18 лет
                                              ✓ Вам N лет

  ☐ Согласен получать рассылку (опционально)

  [Создать аккаунт]
```

**Юридическое обоснование:**

| Row | Тип | Legal basis | Audit row |
|---|---|---|---|
| 1 (T&C+Privacy) | Civil-law acceptance (ГК ст.435 oferta + 152-ФЗ ст.18.1 публикация) | Не 152-ФЗ ст.9 consent; combinable | 2 UUIDs (TERMS + PRIVACY) с mode=CLICK |
| 2 (PD) | 152-ФЗ ст.9 + 156-ФЗ separate-document | Отдельный документ | 1 UUID (PD_CONSENT) с mode=CLICK |
| 3 (Age) | Self-declaration of legal capacity (ГК ст.21) | Не consent; статус факт | 1 UUID (AGE_DECLARATION) с mode=CLICK |
| DOB input | Data field, не consent | Покрывается PD-consent purpose list | Запись в users.birth_date + server-side computeAge |
| Marketing (opt) | 38-ФЗ ст.18 strict opt-in | Отдельный документ | 0 UUIDs если не отмечено; ConsentPreferences.marketing=GRANTED если отмечено |

**Защищённость от false attestation:** `state.acceptances` содержит ТОЛЬКО
UUIDs которые юзер реально кликнул. Backend `LegalGateService` валидирует
что в acceptances пришли все 4 mandatory UUIDs (TERMS+PRIVACY+PD+AGE).

**Server authoritativeness:** `AuthService.completePendingRegistration`
независимо считает `computeAge(birthDate, serverClock) >= 18`. Mismatch =
`AGE_DECLARATION_MISMATCH` audit + 400.

---

## 5. Identified gaps в текущей implementation (action items)

### CRITICAL

1. **Identifier microcopy** (`qleex-web/src/components/auth/steps/AuthIdentifierStep.tsx:254`)
   - Текущий: «Нажимая «Получить код», вы соглашаетесь с Условиями и Политикой»
   - Новый: «Нажимая «Получить код», вы подтверждаете, что ознакомлены с Условиями использования и Политикой конфиденциальности»
   - Замена «соглашаетесь» → «подтверждаете ознакомление» — civil-law oferta-style, не consent claim

2. **RANKING_POLICY + DISPUTE_PROCEDURE missing backend** (`Qleex/.../legal/enums/LegalDocumentType.kt`)
   - 289-ФЗ effective 1 окт 2026
   - V63 migration необходим — seed документов с effective_at=2026-10-01
   - НЕ добавлять в mandatory gate (они reference-only)

### HIGH

3. **Terms 13.4 — 38-ФЗ marketing cross-ref** (`features/legal/TermsPage.tsx`)
4. **Master Terms — RKN notification threshold** (`app/legal/master-terms/page.tsx`)
5. **`acceptance_mode` column в `user_legal_acceptances`** (V64 migration)

### MEDIUM

6. **Server-side age check** (`AuthService.completePendingRegistration`)
7. **DPIA update** — birthDate как обязательное поле, retention, DSAR
8. **Sentry breadcrumb scrubbing** — DOB не должно попадать в error events

### LOW

9. **Future-dated docs banner** — «Действует с 1 окт 2026» на Ranking + Dispute
10. **Synthetic AGE_DECLARATION page** — создать страницу или обнулить content_url в seed

---

## 6. DPO sign-off (PLACEHOLDER — заполняется legal counsel)

```
☐ DPO/legal counsel reviewed this research file
☐ Chosen UI shape: 3-checkbox honest (PD/AGE separate; T&C+Privacy combined; optional marketing)
☐ Approved combined T&C+Privacy checkbox (one acceptance row для T&C + one для PRIVACY с mode=CLICK)
☐ Approved DOB input как mandatory data field
☐ Approved server-side age authoritative check
☐ Approved 14-day A/B rollout window

Signed by: ________________________  (DPO / Head of Legal)
Date: 2026-__-__
PR link для merge: ________________________
```

---

## 7. Sources

### Russian law

- [156-ФЗ от 24.06.2025 — официальная публикация](http://publication.pravo.gov.ru/document/0001202506240021)
- [Гарант — Согласие отдельно с 1 сент 2025, штрафы до 700k₽](https://www.garant.ru/article/1862510/)
- [КонтурЭкстерн — изменения согласия с 1 сентября 2025](https://www.kontur-extern.ru/info/25593-oformit_soglasie_na_obrabotku_personalnyx_dannyx)
- [Habr / InfoWatch — что было в 2025, что делать в 2026](https://habr.com/ru/companies/infowatch/articles/989886/)
- [Habr — где обязательно отдельное согласие](https://habr.com/ru/articles/955092/)
- [vc.ru/legal/714454 — формы согласий, browse-wrap deprecated](https://vc.ru/legal/714454-formy-sbora-soglasii-na-saite-otkapyvaem-zarytuyu-sobaku)
- [profdelo.com — «Галочка которая стоит миллионы»](https://www.profdelo.com/blog/galochka-kotoraya-stoit-milliony-pochemu-soglasie-po-umolchaniyu-bolshe-ne-schitaetsya-soglasiem/)
- [adlook.me — ПДн на сайте 2026 — требования и шаблоны](https://adlook.me/blog/articles/personalnye-dannye-na-sajte/)
- [152-ФЗ ст.9 (КонсультантПлюс)](https://www.consultant.ru/document/cons_doc_LAW_61801/6c94959bc017ac80140621762d2ac59f6006b08c/)
- [megagroup.ru — Персональные данные на сайте 2026: pre-checked запрещён](https://megagroup.ru/blog/chto-izmenilos-v-sbore-personalnyh-dannyh-i-pochemu-eto-vazhno-dlya-biznesa)

### Competitor research

- [DIKIDI — согласия в системе онлайн-записи](https://support.dikidi.net/ru/knowledge-bases/4/articles/1318-soglasiya-na-obrabotym-personalnyih-dannyih-i-rassyilok)
- [Profi.ru registration page](https://profi.ru/registration/)
- [Ozon — настройки аккаунта (DOB field)](https://docs.ozon.ru/common/en/my-settings/my-account/)
- [Ozon двухэтапная проверка возраста через Цифровой ID (1 апр 2026)](https://www.retail.ru/news/ozon-vnedrit-dvukhetapnuyu-proverku-vozrasta-s-pomoshchyu-max-1-aprelya-2026-276208/)
