# Wave 0 baselines — 2026-05-21 prod-readiness audit fix sweep

Read-only inventory captured before any wave touches production code.

## Артефакты

| Файл | Что |
|---|---|
| `qleex-web-envelope-callsites.md` | F10 inventory: `.data!` (73), `.success` (159, mostly toast), `.errorCode` (8) |
| `booking-repo-fetch-cardinality.md` | B5 decision: two-query pattern для всех 3 методов |
| `sentry-init-files.md` | F1 prerequisite check — все 3 init файла существуют |
| `ts-strict-error-baseline.md` | F23/Wave 11 baseline — 518 ошибок |
| `outbox-handler-idempotency.md` | Wave 2c gate — 6 of 11 handlers UNSAFE TO REPLAY |
| `support-host-status.md` | F27 gate — backend знает host, DNS не настроен |
| `cloudflare-ip-ranges.md` | F26 trusted-proxy allowlist source |
| `windows-side-commands.md` | SQL/команды для Kirill на Windows (yc) |
| `merge-strategy.md` | mac-dev → master = merge-commit (preserves trail) |

## Plan impact summary

- **Wave 2c gated**: 6 outbox handlers требуют идемпотентности fix ДО V58 dedup flag flip. Добавляется sub-wave 2b.5 "outbox handler idempotency hardening".
- **Wave 6**: F1 Sentry init не требует создания файлов — все 3 уже на диске. DSN region не задокументирован (env-driven), отдельный backlog item.
- **Wave 8**: F27 deferred до DNS deploy (host known to backend но DNS не резолвится).
- **Wave 11**: 518 ошибок → 4 sub-commits по plan template (>500 threshold).
- **Wave 4**: `.success` mostly toast — envelope guard safer than expected. Только ~8-15 настоящих `.success`-branch sites.
