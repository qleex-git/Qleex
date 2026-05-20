# Windows-side commands для Wave 0 завершения

Per `CLAUDE.md` TEMP note: cloud ops (`tofu`, `yc`, SSH to prod VM) выполняются с Windows-машины. Эти команды Kirill запускает из Windows git-bash. Результаты копирует обратно в этот файл.

## 1. notification_category_opt_outs duplicate check (V57c gate)

Подключиться к staging managed-postgresql, прогнать:

```bash
# From Windows git-bash with yc CLI authenticated
yc managed-postgresql cluster get-hosts <staging-cluster-name> --format=json | jq -r '.[] | select(.role=="MASTER") | .name'
# pick the master hostname, then:
PGPASSWORD="<staging-password>" psql -h c-<cluster-id>.rw.mdb.yandexcloud.net -U qleex -d qleex -c "
SELECT user_id, category, COUNT(*) AS dupe_count
FROM notification_category_opt_outs
GROUP BY user_id, category
HAVING COUNT(*) > 1
ORDER BY dupe_count DESC
LIMIT 50;
"
```

**Expected:** 0 rows.

**If non-zero on staging:** Wave 1c V57_08 (DO block) уже catch'ит дубликаты — но better to dedup proactively. Pre-step:
```sql
-- preview which row to keep (latest by updated_at)
WITH ranked AS (
  SELECT id, user_id, category, updated_at,
         ROW_NUMBER() OVER (PARTITION BY user_id, category ORDER BY updated_at DESC) AS rn
  FROM notification_category_opt_outs
)
SELECT id, user_id, category, rn FROM ranked WHERE rn > 1 LIMIT 50;

-- after manual review, actual delete
DELETE FROM notification_category_opt_outs
WHERE id IN (
  SELECT id FROM (
    SELECT id, ROW_NUMBER() OVER (PARTITION BY user_id, category ORDER BY updated_at DESC) AS rn
    FROM notification_category_opt_outs
  ) sub WHERE rn > 1
);
```

**Also run against prod** (same query) before Wave 1c master merge.

Capture result here:
```
<paste output once run>
```

## 2. T-Bank webhook IP allowlist source (L4 gate)

Goal: determine whether L4 is implementable as hard reject (T-Bank publishes their IPs) или должна остаться deferred-with-monitoring.

Manual check:
- T-Bank dev portal: https://www.tbank.ru/kassa/dev/payments/ (или подобная страница для webhooks)
- Поиск "IP-адреса", "webhook IP", "allowlist", "разрешённые адреса"
- Если опубликовано — скопировать список сюда

Capture:
```
T-Bank webhook IPs (as of 2026-05-21):
<paste list or "NOT PUBLISHED" if no allowlist available>
```

Если NOT PUBLISHED — Wave 3 mark L4 как `[DEFERRED-WITH-MONITORING: T-Bank does not publish webhook IPs; soft-accept + alert remain]`. Wave 3 commits только Prometheus alert rule, без hard reject.

## 3. Sentry DSN region (informational)

From Lockbox / staging env:
```bash
# Read prod Sentry DSN (be careful — DON'T paste back into chat per ~/.claude/rules/common/warn-before-token-output.md style)
yc lockbox payload get <secret-id-for-sentry-dsn> --format=json | jq -r '.entries[0].text_value'
```

**Treat as token — don't paste back.** Just check the host portion:
- `o*.ingest.sentry.io` → US region
- `o*.ingest.de.sentry.io` → EU region
- Self-hosted → custom domain

Capture region only:
```
Sentry DSN region: <US | EU | self-hosted>
```

If US — flag в backlog: "RU ingestion reliability — consider EU or GlitchTip self-hosted".

## 4. After all checks complete

Update `pre-wave/README.md` summary with captured results.

Commit Wave 0 with: `docs(audit): Wave 0 pre-implementation baselines (envelope inventory, B5 cardinality, TS strict 518, idempotency review, support host status, CF IPs, win-side dedup verified)`.
