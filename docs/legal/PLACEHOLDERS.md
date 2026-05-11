# Legal-template placeholder glossary

T21 deliverable — operator-facing reference for filling 10 legal templates
(`docs/legal/*.md` + `docs/legal/internal/*.md`) when juriduca lite is
registered and pre-launch is imminent.

> **Goal:** zero manual search-and-replace. Operator fills one
> `operator-info.env` file, runs `scripts/legal-substitute.sh`, lawyer
> reviews the rendered `dist/legal/` tree, signs the relevant docs.

## TL;DR — operator workflow

```bash
# 1. Copy the example and fill real values
cp docs/legal/operator-info.env.example docs/legal/operator-info.env
$EDITOR docs/legal/operator-info.env

# 2. Render filled templates into dist/
scripts/legal-substitute.sh docs/legal/operator-info.env dist/legal

# 3. Verify zero unresolved placeholders
grep -rn '{{' dist/legal/ && echo 'UNRESOLVED ↑' || echo 'OK — all placeholders resolved'

# 4. Hand dist/legal/ to lawyer for review + signing
```

**`operator-info.env` is in `.gitignore`** — it contains real legal-entity
data (ИНН, юр. адрес, ФИО директора). Never commit. Lockbox / 1Password
keeps the canonical copy.

## Placeholder categories

### 1. Operator identity (юридическое лицо)

Source: ЕГРЮЛ выписка (ООО) / ЕГРИП (ИП). Pull from
nalog.gov.ru/rn77/ after registration. These are stable post-registration
— update only if the entity reorganises.

| Placeholder | What | Example (ИП) | Example (ООО) | Used in |
|---|---|---|---|---|
| `{{operator_legal_name}}` | Полное название юрлица | `ИП Иванов Иван Иванович` | `Общество с ограниченной ответственностью «Qleex»` | all 10 templates |
| `{{operator_inn}}` | ИНН (10 цифр ООО / 12 цифр ИП) | `771234567890` | `7712345678` | all 10 templates |
| `{{operator_kpp}}` | КПП (только ООО, не ИП) | — | `771201001` | rkn-notification-template |
| `{{operator_ogrn}}` | ОГРН (13 ООО) / ОГРНИП (15 ИП) | `321774600123456` | `1237700123456` | S7, S9, rkn-notification |
| `{{operator_address}}` | Юр. адрес из ЕГРЮЛ/ЕГРИП | `123456, г. Москва, ул. ...` | `125009, г. Москва, ул. ...` | S7, rkn-notification |
| `{{operator_postal_address}}` | Почтовый адрес (может ≠ юр.) | same as юр. for ИП обычно | `125009, г. Москва, а/я 42` | S8, S13, S14 |
| `{{operator_city}}` | Город — только city (для бланка приказа) | `Москва` | `Москва` | S8, S12 |
| `{{operator_email}}` | Корпоративный email | `legal@qleex.com` | `legal@qleex.com` | rkn-notification |
| `{{operator_phone}}` | Корпоративный телефон | `+7 495 123-45-67` | `+7 495 123-45-67` | S14 |
| `{{operator_director}}` | Генеральный директор (ООО) / сам ИП | `Иванов И. И.` | `Петров П. П.` | S5, S6, S7, S8, S13, breach-runbook, rkn-notification |

### 2. Responsible officer (ответственный за обработку ПДн)

152-ФЗ ст.22.1: оператор обязан назначить ответственного приказом
(шаблон S8). На ИП обычно сам ИП = и директор и ответственный; на ООО
часто отдельный сотрудник (юрист / DPO / head of security).

| Placeholder | What | Example | Used in |
|---|---|---|---|
| `{{operator_responsible_officer}}` | ФИО ответственного | `Сидоров С. С.` | breach-runbook, S5–S9, S12, S13, S14 |
| `{{operator_responsible_officer_position}}` | Должность ответственного | `Юрист по защите данных` | S6, S7, S8, S12 |
| `{{operator_responsible_officer_phone}}` | Прямой телефон ответственного | `+7 495 123-45-71` | S8 |
| `{{operator_responsible_officer_deputy}}` | Заместитель (если есть; иначе =основной) | `Сидоров С. С.` | S8 |
| `{{operator_responsible_officer_deputy_position}}` | Должность заместителя | `Юрист по защите данных` | S8 |
| `{{operator_security_phone}}` | Телефон security дежурного для breach-runbook | `+7 495 123-45-99` | breach-runbook |

### 3. Order metadata (для приказов S7, S8, S12)

Заполняются на момент подписания приказа. Если у вас нет внутренней
системы нумерации приказов — начните с `1` и увеличивайте.

| Placeholder | What | Example | Used in |
|---|---|---|---|
| `{{order_number}}` | Номер приказа о назначении ответственного | `1-ПДн` | S8, rkn-notification |
| `{{order_date}}` | Дата подписания приказа (ISO `YYYY-MM-DD`) | `2026-05-15` | rkn-notification |
| `{{order_day}}` | День (число без ведущего нуля) | `15` | S8 |
| `{{order_month_word}}` | Месяц прописью | `мая` | S8 |
| `{{order_year}}` | Год (4 цифры) | `2026` | S8, S12 |
| `{{order_effective_date}}` | Дата вступления в силу (`YYYY-MM-DD`) | `2026-05-15` | S8 |
| `{{commission_order_number}}` | Номер приказа о комиссии по оценке вреда (S7) | `2-ПДн` | S7 |
| `{{commission_order_date}}` | Дата приказа о комиссии S7 | `2026-05-16` | S7 |
| `{{commission_destruction_order_number}}` | Номер приказа о комиссии по уничтожению ПДн (S12) | `3-ПДн` | S12 |
| `{{commission_destruction_order_date}}` | Дата приказа S12 | `2026-05-17` | S12 |
| `{{commission_member_legal}}` | Член комиссии — юрист | `Сидоров С. С.` | S7, S12, breach-runbook |
| `{{commission_member_security}}` | Член комиссии — безопасность | `Петров П. П.` | S7, S12 |
| `{{commission_member_devops}}` | Член комиссии — DevOps | `Иванов И. И.` | S12 |

### 4. Document metadata

| Placeholder | What | Example | Used in |
|---|---|---|---|
| `{{date_of_signing}}` | Дата подписания текущего документа | `2026-05-15` | все 10 шаблонов |
| `{{year}}` | Текущий год (4 цифры) — для срока действия документа | `2026` | S14 |
| `{{processing_start_date}}` | Дата начала обработки ПДн (для S9) | `2026-05-15` | S9 (legacy — может уже нет в текущей версии) |
| `{{authors}}` | Авторы документа (для breach-runbook) | `Иванов И., Петров П.` | breach-runbook |
| `{{tech_lead}}` | ФИО technical lead на момент breach | `Петров П. П.` | breach-runbook |
| `{{communications_lead}}` | ФИО communications lead | `Иванова И. И.` | breach-runbook |
| `{{seq}}` | Sequence number — заполняется при подаче конкретного запроса в S14 | `1`, `2`, … | S14 |

### 5. RKN references

Ссылки на нормативные приказы. Обновляются при их пересмотре регулятором.

| Placeholder | What | Example | Used in |
|---|---|---|---|
| `{{rkn_order_no}}` | Номер приказа РКН об уведомлении (заменил 178 → 274) | `274` | S12 |
| `{{rkn_order_date}}` | Дата приказа РКН | `30.07.2024` | S12 |

### 6. Incident-specific (filled per-incident, NOT pre-launch)

Заполняются ТОЛЬКО при использовании шаблона для конкретного инцидента.
Не нужно подставлять при первичной выкатке — это runtime-данные.

| Placeholder | What | Example | Used in |
|---|---|---|---|
| `{{incident_id}}` | ID инцидента (внутренний) | `INC-2026-05-15-01` | breach-runbook |
| `{{incident_title}}` | Краткое название инцидента | `Утечка email-адресов через S3 misconfig` | breach-runbook |

## Validation rules (sed-script checks)

`scripts/legal-substitute.sh` валидирует основные поля до подстановки:

| Field | Regex | Error message |
|---|---|---|
| `operator_inn` | `^[0-9]{10}$` (ООО) или `^[0-9]{12}$` (ИП) | "ИНН должен содержать 10 (ООО) или 12 (ИП) цифр" |
| `operator_kpp` | `^[0-9]{9}$` или пусто (ИП) | "КПП должен содержать 9 цифр или быть пустым для ИП" |
| `operator_ogrn` | `^[0-9]{13}$` (ОГРН) или `^[0-9]{15}$` (ОГРНИП) | "ОГРН должен быть 13 цифр (ООО) или 15 цифр (ИП)" |
| `operator_email` | `.+@.+\..+` | "operator_email не похож на email" |
| `date_of_signing` | `^[0-9]{4}-[0-9]{2}-[0-9]{2}$` | "Дата должна быть в ISO-формате YYYY-MM-DD" |

Если значение не задано в env-файле → скрипт выдаёт **FAIL** с списком
unresolved placeholders. Никаких silent-defaults — пустая строка в legal
документе хуже чем явный crash.

## Per-template signing checklist

| Template | Signs | When | Notes |
|---|---|---|---|
| `S5__threat-model.md` | Директор + ответственный | до запуска обработки ПДн | пересматривается 1×/год |
| `S6__information-security-policy.md` | Директор | до запуска | публичная политика ИБ (внутренняя) |
| `S7__pd-damage-assessment.md` | Комиссия (3 чел.) | до запуска | Приказ РКН 178 (legacy) / 274 (current) |
| `S8__responsible-officer-order.md` | Директор | до запуска | назначение ответственного по 152-ФЗ ст.22.1 |
| `S9__pd-processing-registry.md` | Ответственный | до запуска | реестр операций по 152-ФЗ ст.18.1 ч.2 |
| `S12__pd-destruction-journal.md` | Ответственный + комиссия | начат до запуска, ведётся постоянно | журнал уничтожения ПДн |
| `S13__ranking-policy.md` | Директор | до запуска | 289-ФЗ ст.13 — публикуется на сайте |
| `S14__dispute-procedure.md` | Директор | до запуска | 289-ФЗ ст.13 — досудебная процедура |
| `breach-runbook.md` | — (internal) | по требованию инцидента | не подписывается, оперативный документ |
| `rkn-notification-template.md` | Директор | при подаче в РКН | до начала обработки ПДн (152-ФЗ ст.22) |

## See also

- [Sprint 5 audit](../../legal-implementation-2026-05.md) — статус templates
- [breach-runbook.md](breach-runbook.md) — операционный документ при breach
- [README.md](README.md) — общий рабочий процесс legal-документов
