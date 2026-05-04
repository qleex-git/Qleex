# Legal templates

Working drafts for situations where speed matters more than
inventing wording during the incident.

> ⚠️ **All templates require legal-counsel review before use.**
> They are starting points. Treat them as expert checklists, not
> autopilot.

## Contents

| File | Trigger | Deadline |
|---|---|---|
| [`rkn-breach-notification.md`](rkn-breach-notification.md) | Confirmed PII breach | 24h to Roskomnadzor |
| [`user-breach-email.md`](user-breach-email.md) | Same breach | 72h to subjects |
| [`dpa-template.md`](dpa-template.md) | New B2B salon onboarding | Pre-signing |

## Filing convention

When you USE one of these templates for a real event:

- For Roskomnadzor submission: file the filled copy under
  `docs/legal/breach-notifications/<YYYY-MM-DD>-<slug>.md` for
  audit trail. Include receipt number from РКН.
- For user emails: keep the sendList + delivery telemetry (sent /
  bounced / opened) in `docs/postmortems/<incident>.md` rather
  than here.
- For DPAs: signed copies live in the company's contract management
  system (1Password vault / Notion / wherever HR keeps these).
  Don't store signed PDFs in the git repo.

## Workflow during an incident

```
T+0:    Incident detected → docs/runbooks/data-breach.md
                            ↓
T+1h:   Forensic snapshot (deploy/scripts/preserve-incident-logs.sh)
                            ↓
T+2-4h: Internal triage; legal counsel engaged
                            ↓
T+12h:  Draft RKN notification using rkn-breach-notification.md
                            ↓
T+18h:  Counsel approval; submit RKN form
                            ↓
T+24h:  RKN submission deadline (DO NOT MISS)
                            ↓
T+24-48h: Build sendList; draft user-breach-email.md
                            ↓
T+72h:  User notification deadline (DO NOT MISS)
                            ↓
T+5d:   Internal postmortem (docs/postmortems/) drafted
                            ↓
T+30d:  RKN follow-up window closes; postmortem action items in flight
```

## See also

- 152-ФЗ — https://www.consultant.ru/document/cons_doc_LAW_61801/
- Roskomnadzor portal — https://pd.rkn.gov.ru/
- Internal: `docs/runbooks/data-breach.md`
