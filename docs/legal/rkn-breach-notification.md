# Roskomnadzor breach-notification template

**Status**: pre-fill template + submission walkthrough.
**Trigger**: PII leak / unauthorized access confirmed (see `docs/runbooks/data-breach.md`).
**Deadline**: ≤24 hours from detection per 152-ФЗ Art. 21 §3.1 (introduced
2022-09 amendment, mandatory since 2022-09-01).
**Submission portal**: https://pd.rkn.gov.ru/operators-registry/notification-incident/

> ⚠️ **Don't draft this from scratch during an incident.** Use this
> template, fill the placeholders, have legal counsel approve, submit
> within 24h. Set a hard timer when the breach is detected — clock
> doesn't pause for "we're investigating".

---

## Pre-flight (operator gathers before drafting)

| Field | Where to find |
|---|---|
| Operator full name | charter / реестр операторов ПДн (search by ИНН) |
| Operator ИНН | charter |
| Operator OGRN | charter |
| Registry number (Реестр операторов ПДн) | https://pd.rkn.gov.ru/operators-registry/operators-list/ — search by ИНН |
| Incident UTC start | first suspicious entry in `audit_events` |
| Incident UTC end (if contained) | last suspicious entry / containment timestamp |
| Affected subjects count (estimate) | SQL: `SELECT count(distinct actor_id) ...` from incident-window query in data-breach.md |
| Categories of data affected | see "Categories matrix" below |
| Cause classification | see "Cause matrix" below |
| Containment measures already taken | from data-breach.md "First 5 minutes" actions |
| Planned remediation | from postmortem action items |
| DPO contact (privacy@qleex.com / phone) | Yandex 360 admin OR designated DPO |

---

## Submission body (Russian, copy-paste-ready)

```
Уведомление об инциденте, связанном с обработкой персональных данных,
направляется в соответствии с ч. 3.1 ст. 21 Федерального закона
от 27.07.2006 № 152-ФЗ «О персональных данных».

1. Сведения об операторе:
   Наименование: <ООО «...»>
   ИНН: <...>
   ОГРН: <...>
   Регистрационный номер в Реестре операторов: <...>
   Адрес местонахождения: <...>

2. Время инцидента:
   Дата и время начала (UTC): <YYYY-MM-DD HH:MM>
   Дата и время начала (МСК): <YYYY-MM-DD HH:MM>
   Дата и время выявления: <YYYY-MM-DD HH:MM МСК>
   Дата и время локализации (если уже): <... или «локализация продолжается»>

3. Категории затронутых ПДн:
   <отметить применимое, использовать формулировки из 152-ФЗ ст. 3>
   ☐ Общедоступные ПДн
   ☐ ФИО / контактные данные (телефон, email)
   ☐ Биометрические ПДн (фото лица для аватара) — да/нет
   ☐ Специальные категории ПДн (ст. 10) — здоровье, иное — да/нет
   ☐ Платёжная информация (статус транзакций, без полных карточных данных)
   ☐ Геолокация (IP-адреса)
   ☐ Иное: <...>

4. Количество затронутых субъектов ПДн:
   Точно/оценочно: <число>
   Метод оценки: <SQL запрос по audit_events за окно инцидента>

5. Причина инцидента:
   <выбрать одну>
   ☐ Несанкционированный (случайный) доступ
   ☐ Несанкционированная (случайная) передача
   ☐ Несанкционированное (случайное) распространение
   ☐ Несанкционированное (случайное) изменение
   ☐ Несанкционированное (случайное) блокирование
   ☐ Несанкционированное (случайное) удаление
   ☐ Несанкционированное (случайное) уничтожение
   ☐ Иные неправомерные действия

   Краткое описание (на простом языке, без технического жаргона):
   <напр. «Один из членов команды поддержки воспользовался полномочиями
   для просмотра данных за пределами рабочих обязанностей. Аномалия
   обнаружена системой аудита и подтверждена при ручной проверке.»>

6. Меры, уже принятые для локализации и устранения последствий:
   <напр.:
    - Заблокирован доступ виновного сотрудника в момент обнаружения
      аномалии (ЧЧ:ММ МСК).
    - Все JWT-сессии указанного аккаунта аннулированы.
    - Создан криминалистический снимок логов, аудита, дампа БД.
    - Цепочка целостности audit-журнала проверена и не нарушена.
   >

7. Планируемые меры:
   <напр.:
    - Внедрение принципа разделения полномочий: роли ADMIN/SUPPORT
      будут разнесены на два независимых субъекта.
    - Двухфакторная аутентификация для всех ролей с доступом к ПДн.
    - Аудит инцидента в виде blameless postmortem с публикацией внутренних
      action items в течение 7 рабочих дней.
   >

8. Контактное лицо со стороны оператора (DPO):
   ФИО: <...>
   Должность: <...>
   Телефон: <+7 ...>
   Email: privacy@qleex.com

9. Прилагаемые документы:
   - <если применимо> Внутренний акт инцидента №<...> от <дата>
   - <если применимо> Заявление о компрометации от пользователя <...>

Уведомление направлено: <ФИО оператора-подписанта>, <дата>
```

---

## Categories matrix (помогает заполнить п.3)

| Сущность Qleex | Поля 152-ФЗ |
|---|---|
| `users.phone`, `users.email` | контактные данные |
| `users.name` | ФИО |
| `users.avatarUrl` (фото лица для портрета) | биометрические ПДн |
| `master_profiles.bio`, `portfolio_photos.*` | общедоступные ПДн (если профиль публичный) — но при утечке доступа к ПРИВАТНЫМ surfaces всё равно подлежит уведомлению |
| `bookings.*` | данные об услугах — НЕ ПДн сами по себе, но связанные с ФИО становятся ПДн в составе записи |
| `payments.amount_kopecks`, `payments.external_id` | финансовая информация о транзакциях (полные карточные данные мы не храним — PCI scope minimised) |
| `audit_events.metadata` (IP-адреса) | технические идентификаторы (могут быть ПДн в зависимости от контекста — в РФ судебная практика не признаёт IP однозначно ПДн, но указываем для прозрачности) |
| `chat_messages.body` | переписка (особо охраняемая категория де-факто; РКН требует уведомление) |
| `consent_audit.*` | мета-данные о согласиях — не ПДн, но утечка указывает на несанкционированный доступ к таблицам |

---

## Cause matrix (п.5 — quick reference)

| Сценарий | Категория |
|---|---|
| Skid scanner забрёл через open S3 bucket | несанкционированный доступ + распространение |
| Утечка JWT_SECRET → массовая выдача fake токенов | несанкционированный доступ |
| Misconfig экспозит PII в logs / Sentry → sub-processor может видеть | несанкционированная передача |
| Stuck `audit_events` write → blamed actor data permanently mis-attributed | несанкционированное изменение |
| Insider drops таблицу или DROP CASCADE | несанкционированное удаление |
| Backup tape потеряна без шифрования | несанкционированная передача (потенциальная) |

---

## Submission walkthrough

1. **Open** https://pd.rkn.gov.ru/operators-registry/notification-incident/ from a clean
   browser session (do NOT mix with administrative cabinets where you have other
   credentials cached).
2. **Verify operator** by ИНН / OGRN — page loads pre-filled with company data
   from the Реестр.
3. **Paste body** from this template into the form's "описание" field. Most fields
   have dedicated form inputs — fill those first; the описание is a free-form
   complement.
4. **Attach** any criminalistic exports created via `deploy/scripts/preserve-incident-logs.sh`
   (compressed tarball + sha256 — РКН accepts attachments up to 25 MB).
5. **Submit + capture** the receipt number. Save to internal incident ticket.
6. **72-hour follow-up** (separate, see `user-breach-email.md`) — notify affected
   subjects directly.

## Post-submission

- РКН typically responds within 5-7 business days requesting clarifications.
- Maintain the incident timeline document in `docs/postmortems/` even after
  resolution; РКН can request follow-up information up to 30 days post-incident.
- File a copy of the submitted notification (with receipt number) under
  `docs/legal/breach-notifications/<incident-id>.md` for audit trail.

## See also

- 152-ФЗ ст. 3 (definitions of personal data categories)
- 152-ФЗ ст. 21 §3.1 (24h notification obligation)
- 152-ФЗ ст. 22.1 (operator registration)
- РКН guidance: https://pd.rkn.gov.ru/library/methodologic-recommendations/
- Internal: `docs/runbooks/data-breach.md`, `docs/legal/user-breach-email.md`
