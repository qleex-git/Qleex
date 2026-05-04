# User breach-notification email template

**Status**: copy-paste template; localise per-incident.
**Trigger**: PII leak confirmed and Roskomnadzor notified (`docs/legal/rkn-breach-notification.md`).
**Deadline**: ≤72 hours from detection per 152-ФЗ Art. 21 §3.1 (subject notification clock).

> ⚠️ Legal counsel must approve the final wording. This template is a
> starting point, not a substitute for review. The wording matters —
> overly defensive language can trigger lawsuit risk; overly apologetic
> language can be read as admission of negligence beyond the actual
> incident scope. Stick to facts.

---

## Plain-language principles (don't deviate)

1. **Tell users what happened in one sentence.** No technical jargon.
2. **Tell them what data was affected.** Specifically, in their words.
3. **Tell them what we already did.** What's been fixed; what's still in progress.
4. **Tell them what they should do.** Reset, watch for phishing, contact us.
5. **Tell them how to reach us.** Direct email + form, NOT a Telegram bot.
6. **No marketing.** Don't include CTAs to book, promo codes, or "we're sorry, here's a discount". That reads as gross.
7. **No legalese.** Russian users will mistrust a wall of юридического жаргона. Lawyers may insist on some — minimise.

---

## Email — Russian

**Subject**: `Важное уведомление: инцидент с вашими данными в Qleex`

```
Здравствуйте, <имя>.

Сообщаем вам, что <дата UTC, например 5 мая 2026 года> в системе Qleex
произошёл инцидент, затронувший ваши данные.

ЧТО СЛУЧИЛОСЬ
<одно предложение, простыми словами. Например:
«Сотрудник, имевший расширенные права доступа, просмотрел список
бронирований за пределами своих рабочих обязанностей. Это не
утечка наружу — данные не были переданы третьим лицам, но мы
уведомляем всех, чьи записи могли быть затронуты.»>

ЧТО МЫ УЗНАЛИ ПРО ВАС
К данным, которые могли быть просмотрены, относятся:
<список конкретно — НЕ полный профиль, а ровно те поля, что были
затронуты. Например:
- Ваше имя и номер телефона
- История бронирований за период с <дата> по <дата>
Не было затронуто:
- Платёжная информация (полные данные карты мы не храним — это
  обрабатывает банк)
- Содержание чата с мастером
- Фотографии в портфолио или аватар>

ЧТО МЫ СДЕЛАЛИ
- Доступ виновного сотрудника заблокирован <дата UTC> в <ЧЧ:ММ МСК>.
- Все ваши авторизованные сессии в Qleex принудительно завершены —
  при следующем входе вас попросят авторизоваться заново через OTP.
- Подан рапорт в Роскомнадзор (как требует 152-ФЗ).
- Запущена внутренняя проверка для ужесточения процессов выдачи прав.

ЧТО ВАМ ДЕЛАТЬ
- При следующем входе Qleex попросит вас подтвердить телефон через
  OTP-код. Это нормально — это та самая принудительная переавторизация.
- Если вы получили подозрительные сообщения «от Qleex» с просьбой
  перейти по ссылке, ввести код или сообщить пароль — НЕ ОТВЕЧАЙТЕ
  и сразу напишите нам на privacy@qleex.com. Мы никогда не
  запрашиваем коды и пароли в сообщениях.
- Если вы заметите подозрительные бронирования / списания — также
  на privacy@qleex.com.

ЕСЛИ У ВАС ВОПРОСЫ
Напишите на privacy@qleex.com. Отвечает наш специалист по
персональным данным (DPO), не бот. Время ответа — до 1 рабочего дня.

Приносим извинения за беспокойство и спасибо за доверие.

С уважением,
команда Qleex
```

---

## Email — English (для англоязычных subjects, если применимо)

**Subject**: `Important: data incident affecting your Qleex account`

```
Hi <name>,

We're writing to let you know that on <date UTC>, an incident
occurred at Qleex that may have affected your data.

WHAT HAPPENED
<one plain-language sentence>

WHAT WE LEARNED ABOUT YOU
Data that may have been viewed:
<specific list>
Data NOT affected:
<specific list>

WHAT WE'VE DONE
<bullet list>

WHAT YOU SHOULD DO
- On your next login, Qleex will ask you to re-verify via OTP code.
  This is the forced re-authentication described above.
- If you receive suspicious messages claiming to be from Qleex,
  asking you to click links or share codes/passwords — DO NOT respond
  and email us at privacy@qleex.com.
- Watch for unfamiliar bookings or charges and report to privacy@qleex.com.

QUESTIONS
Email privacy@qleex.com — our Data Protection Officer (DPO) reads
and responds personally within one business day.

We apologise for the disruption and thank you for your trust.

— The Qleex team
```

---

## Delivery mechanism

- **Primary**: email via `noreply@qleex.com` SMTP relay (Yandex Mail).
  Personalised (Dear `<name>`) — generic "Dear user" reads as phishing.
- **Secondary**: in-app banner persisting until acknowledged. Use
  feature flag `incident.banner.enabled=true` + the message body in
  Lockbox for the duration of the incident window.
- **NOT**: Telegram bot push. Phishing risk is too high — users have
  no easy way to verify "sender = Qleex" in Telegram.

## Tracking

- Build a sendList from the audit-event query in `docs/runbooks/data-breach.md`
  (DISTINCT actor_ids in the incident window).
- Send via a one-shot ad-hoc job (`deploy/scripts/incident-mail.sh`
  — TODO future), NOT through `BookingEmailSmsNotificationHandler`
  (that's for product flows; mixing creates auditing confusion).
- Capture: how many sent / how many bounced / how many opened
  (if tracking pixel acceptable per legal). Store in
  `docs/postmortems/<incident>.md`.
- Bounces → secondary attempt via the user's `phone` (SMS short
  message + URL to a hosted version of this letter).

## Post-send

- 30-day check-in: any reports from users about phishing claiming
  to be us? File patterns to security training.
- Open a permanent FAQ entry on the website explaining the
  incident, with link to this letter for users who delete email.

## See also

- 152-ФЗ ст. 21 §3.1 — 72-hour subject-notification obligation
- GDPR Art. 34 (parallel structure for EU subjects)
- Internal: `docs/runbooks/data-breach.md`, `docs/legal/rkn-breach-notification.md`
