# Data Processing Agreement (DPA) template — B2B salon clients

**Status**: working template, must be reviewed by legal counsel
before signing with any specific salon. Russian text + English
parallel for cross-border salons (Yerevan, Tbilisi).

This DPA is between **Qleex** (Processor) and a **Salon** (Controller)
when the salon uses Qleex's salon-management surface to process
their own clients' personal data.

> **Why a DPA**: 152-ФЗ Art. 6 §3 + GDPR Art. 28 require a written
> agreement between Controller and Processor describing scope,
> duration, nature, purpose, types of data, categories of subjects,
> and obligations. Without one, the salon (Controller) is in
> violation when they direct us to process data on their behalf.

---

## DPA-1 — Scope

The Processor (Qleex) processes Personal Data on behalf of the
Controller (the Salon) for the following purposes ONLY:

a. Booking management — receiving, storing, displaying client
   bookings owned by the Salon.
b. Client communication — sending booking confirmations, reminders,
   cancellations to the Salon's clients via channels they consented to
   (Telegram, email, SMS).
c. Operational analytics — aggregate metrics scoped to the Salon
   (no cross-salon comparison, no personal-level analytics).
d. Payment intermediation — when payments are enabled, processing
   transactions through T-Bank Acquiring on the Salon's behalf.

The Processor SHALL NOT:
- Use the Personal Data for its own marketing.
- Share the Personal Data with other Salons or unaffiliated parties.
- Train ML models on the Personal Data outside aggregated/anonymised
  metrics.
- Transfer the Personal Data outside the Russian Federation except
  for legally required mirrors (audit logs cold-backups in
  ru-central1-* of Yandex Cloud only).

## DPA-2 — Categories of subjects and data

| Subject | Data categories |
|---|---|
| Salon's clients | ФИО, телефон, email, история бронирований, переписка с мастером, оплаты |
| Salon's masters/staff | ФИО, телефон, email, фото профиля (биометрия), расписание, доход |
| Salon administrators | ФИО, контакты, права доступа |

Special categories (152-ФЗ ст. 10): NONE — Qleex does not knowingly
process health, religion, political views, or other special-category
data on behalf of the Salon. If the Salon needs to record
client-specific medical contraindications, that processing requires
a separate agreement.

## DPA-3 — Duration

This DPA is in effect:
- From the date both parties sign,
- Until 30 days after the Salon ceases using Qleex services,
- Or until the parties terminate via written notice (30-day notice).

Upon termination:
- Salon initiates either DELETE (Qleex hard-deletes within 30 days)
  or EXPORT (Salon receives JSON export of all data, then DELETE).
- Audit logs are retained for 3 years in encrypted cold storage per
  152-ФЗ Art. 22.1 obligations on operators.

## DPA-4 — Subprocessors

The Processor uses the following subprocessors:

| Subprocessor | Purpose | Region | DPA on file |
|---|---|---|---|
| Yandex Cloud (managed PG, S3, KMS) | Infrastructure | RU | yes (Yandex master DPA) |
| T-Bank Acquiring | Payment processing | RU | yes (acquiring agreement) |
| Yandex 360 (SMTP) | Email delivery | RU | yes (Yandex master DPA) |
| Telegram Bot API | Messaging | International | no DPA — Salon must accept that user-initiated Telegram messages are subject to Telegram's own privacy policy |
| SMSC.ru / Telegram Gateway | OTP delivery | RU | yes (per-vendor DPA) |
| Sentry (error tracking) | Operational | DE/US | yes — PII-scrubbed before send (see `docs/runbooks/data-breach.md` Sentry section) |

Adding a new subprocessor requires 30-day prior notice to the Salon.
Salon may object — if no agreement is reached, the parties may
terminate this DPA per DPA-3.

## DPA-5 — Security measures

The Processor implements the following technical and organisational
measures (TOMs):

- Encryption in transit (TLS 1.2+) for all client-to-server channels.
- Encryption at rest for backups (GPG public-key encryption — see
  `deploy/scripts/backup-cold.sh`).
- Audit log with cryptographic chain integrity (SHA-256 chained
  hashes, sealed off-host nightly — see `docs/runbooks/audit-chain-failover.md`).
- Role-based access control with permission-level granularity
  (see `com.qleex.security.Permission`).
- Multi-factor authentication for all staff accounts with access to
  Personal Data (Qleex enforces; Salon's own staff must enable on
  their accounts within Qleex).
- Quarterly access review.
- Annual penetration test (HackerOne / Standoff365 program).
- Incident response procedure (`docs/runbooks/data-breach.md`),
  including 24-hour Roskomnadzor notification commitment per 152-ФЗ.

## DPA-6 — Data subject rights

Per 152-ФЗ Art. 14 + GDPR Art. 15-22, data subjects have rights to:

a. Access — Qleex provides a self-service data-export endpoint
   (`/api/v1/app/me/data-export`) returning JSON ZIP within 30 days
   of request.
b. Rectification — subjects may correct data via account settings;
   Salon-controlled fields require Salon mediation.
c. Erasure — subjects may delete their account
   (`DELETE /api/v1/app/me`); 30-day grace period during which
   restoration is possible, then PII hard-delete (financial records
   kept for tax retention period of 5 years per RF tax law).
d. Restriction — Salon may temporarily disable a client's bookings
   pending dispute resolution.
e. Portability — same as (a).
f. Objection — subjects may withdraw consent for marketing /
   analytics; transactional data (bookings, payments) is processed
   under contract necessity, not consent, per Art. 6.

The Processor (Qleex) handles requests directed to it (via
privacy@qleex.com) and forwards relevant ones to the Salon when
Salon-controlled data is implicated.

## DPA-7 — Breach notification

Per 152-ФЗ Art. 21 §3.1: Processor notifies Controller within 24
hours of detecting a breach affecting the Controller's data.
Notification format: see `docs/legal/rkn-breach-notification.md`
adapted for inter-party communication.

The Controller is responsible for notifying ITS clients (data
subjects) within 72 hours; Processor provides the audit-log
extracts needed to identify affected subjects.

## DPA-8 — Audit rights

The Controller may, with 30 days' written notice and at its own
expense, audit the Processor's compliance with this DPA. Audits
shall:
- Be conducted by an auditor mutually agreed in writing.
- Be scoped to the Salon's own data and only the systems handling it.
- Result in a written report; Processor has 14 days to respond and
  remediate.

In lieu of an in-person audit, Controller may accept the
Processor's annual SOC 2 Type II report (when Qleex achieves SOC 2)
or pentest summary (HackerOne / Standoff).

## DPA-9 — Liability

Each party is liable for damages caused by its own non-compliance
with this DPA. Processor's aggregate liability under this DPA is
capped at the fees paid by the Controller in the 12 months
preceding the incident, EXCEPT for:
- Wilful misconduct
- Breach of confidentiality
- Violations of RF data-protection law where statutory penalties
  apply

## DPA-10 — Governing law and jurisdiction

This DPA is governed by the laws of the Russian Federation. Any
dispute arising hereunder is subject to the courts of <город
головного офиса>.

For cross-border Salons (e.g. RA / GE):
- The Salon (Controller) is responsible for ensuring the Salon's
  own clients consent to data export to RF for processing per local
  law.
- Qleex provides EU-style SCCs as Annex if requested.

---

## Signature block

```
Processor — ООО «Qleex»
Подпись: _____________________
ФИО, должность: _______________
Дата: ________________________

Controller — <Salon legal name>
Подпись: _____________________
ФИО, должность: _______________
Дата: ________________________
```

---

## Annexes (per-Salon customisation)

- **Annex A**: List of authorised Salon staff with access to the
  Salon's Personal Data, with role assignments. Updated by Salon
  as personnel change.
- **Annex B**: Specific subprocessors approved (default list from
  DPA-4; Salon may opt-out of Sentry if they don't accept any
  US/EU egress).
- **Annex C**: Notification contacts (DPO email + phone for both
  parties).
- **Annex D**: Special-category data carve-out (only if Salon
  records medical contraindications — separate consent required).

## Versioning

- v1.0 — 2026-05-05 — initial template
- Bump on every material change; Salons re-sign on bumps.

## See also

- 152-ФЗ ст. 6 §3, ст. 22.1
- GDPR Art. 28 (parallel structure)
- Internal: `docs/runbooks/data-breach.md`, `docs/legal/rkn-breach-notification.md`,
  `docs/legal/user-breach-email.md`
