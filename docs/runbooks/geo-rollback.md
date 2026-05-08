# Geo detection — emergency rollback

Откат geo-detection при инциденте: misdetection в large scale, .dat
corrupted, parser-bug, либо subtle middleware bug.

## Когда применять

- Метрика `geo_detection_total{outcome="fallback"} / total > 50%` дольше 30 минут
- Conversion drop > 10% после rollout этой фичи
- 5xx spike на `/api/v1/public/cities/detect`
- Поток пользовательских жалоб «не мой город»
- `geo_detection_parity_total{result="mismatch_geoname"}` rate spike (Phase 1/2)
- Audit-event `GEO_RATE_LIMIT_EXCEEDED` всплеск (DDoS на endpoint)

## Step 0 — provider-flip rollback (быстрейший, 30 секунд)

**Если проблема в SypexGeo (Phase 2 или 3)** — переключение `app.geo.provider`
обратно на `header` снимает SypexGeo с пути ответов мгновенно. nginx geoip2
block остаётся как safety net до Phase 3 cleanup, поэтому переключение чисто
конфигурационное:

```bash
# 1. Откат на legacy header path
yc lockbox version add e6q89e6ctrlgjcfu3e6r \
    --payload '[{"key":"GEO_PROVIDER","text_value":"header"}]'
# 2. Restart backend (Spring подхватит env var при старте)
ssh deploy@qleex.com 'sudo systemctl restart qleex-backend'
# 3. Verify
curl -s https://qleex.com/api/v1/public/cities/detect | jq .source
# Expected: "GEOIP" (теперь через nginx header path)
```

**Если проблема в parsing/loading SypexGeo .dat** (Health.down() на
`/actuator/health/sypexGeo`) — отключи SypexGeo bean целиком:
```bash
yc lockbox version add e6q89e6ctrlgjcfu3e6r \
    --payload '[{"key":"SYPEXGEO_ENABLED","text_value":"false"}]'
ssh deploy@qleex.com 'sudo systemctl restart qleex-backend'
```

## Step 1 — disable middleware geo-bootstrap (frontend)

Самый быстрый rollback (5 минут): закомментить блок geo-bootstrap в
`src/middleware.ts`. Существующие cookie-обладатели не страдают; новые
visit падают на default Moscow.

```bash
# 1. На локальной машине
git checkout -b hotfix/geo-disable
# 2. Редактируем src/middleware.ts — закомментировать блок:
#    if (ctx === 'client' && decision.kind !== 'redirect' && !cookie) { … }
# 3. Push + tag
git push origin hotfix/geo-disable
gh pr create --title "hotfix: disable geo-bootstrap" --body "Rollback per geo-rollback.md"
gh pr merge --merge
# Vercel/Yandex Cloud auto-deploys this
```

## Step 2 — disable Nginx geoip2 module (backend edge)

Если bug в .mmdb или Nginx. На Ubuntu `apt install libnginx-mod-http-geoip2`
сам прописывает `load_module` в `/etc/nginx/modules-enabled/50-mod-http-geoip2.conf`,
а НЕ в `qleex.conf`. Поэтому отключение модуля делается на уровне modules-enabled
(или мы комментим сам блок `geoip2 { ... }` в `qleex.conf`, тогда он не используется,
но модуль остаётся загруженным — это безопасно).

Способ 1 — отключить модуль целиком (radical):

```bash
ssh deploy@qleex
sudo mv /etc/nginx/modules-enabled/50-mod-http-geoip2.conf \
        /etc/nginx/modules-enabled/50-mod-http-geoip2.conf.disabled
# Также нужно закомментировать блок `geoip2 { ... }` и все proxy_set_header X-Geo-*
# в qleex.conf — иначе nginx -t упадёт на неизвестную директиву geoip2.
sudo nano /etc/nginx/qleex.conf
sudo nginx -t && sudo systemctl reload nginx
```

Способ 2 — оставить модуль загруженным, отключить только наш блок (graceful):

```bash
ssh deploy@qleex
# Закомментировать блок `geoip2 { ... }` (lines 22-27 в qleex.conf) и все
# proxy_set_header X-Geo-* строки. Backend перестанет видеть headers и
# свалится на FALLBACK Moscow — то же самое, что app.geo.auto-detect-enabled=false
# на стороне Spring.
sudo nano /etc/nginx/qleex.conf
sudo nginx -t && sudo systemctl reload nginx
```

Восстановление: `git checkout deploy/nginx/qleex.conf` + `mv ...disabled` обратно.

## Step 3 — drain cookies (если bug в cookie format)

При корruption cookie format (rare):

```bash
# В админке Spring Boot Actuator есть endpoint, либо через миграцию V35:
# UPDATE master_profiles SET fee_promotion_t7_sent_at = NULL WHERE …  -- example
# Для cookie мы не можем drain удалённо — старые cookies потушатся через 1 год.
# Альтернатива: bump cookie name (например, qleex_city_id_v2) в city-cookie.ts
# и redeploy. Старые qleex_city_id игнорируются.
```

## Step 4 — verify

```bash
# 1. Cookie no longer set on first visit:
curl -c - https://qleex.com -H "X-Real-IP: 213.180.193.50" 2>&1 | grep qleex_city
# Should be empty.

# 2. Backend /detect больше не вызывается middleware'ом (look at logs).
sudo tail /var/log/nginx/access.log | grep "/api/v1/public/cities/detect"
# Should drop to ~0 hits/min.

# 3. Frontend default city = Moscow:
curl -s https://qleex.com -H "X-Real-IP: 213.180.193.50" | grep -o 'data-city-id="[^"]*"'
# Should be "moscow"
```

## Step 5 — postmortem

Файл postmortem'а в `docs/postmortems/YYYY-MM-DD-geo-rollback.md`. Шаблон —
`docs/runbooks/postmortem-template.md`.

Триггеры обязательные:
- Какая метрика первой загорелась
- Время от триггера до rollback
- Был ли auto-rollback (если нет — добавить alert rule в Grafana)
- Корневая причина (blameless)
- Action items с owners

## Re-enable

После исправления:
1. Раскомментить middleware blocks + Nginx geoip2
2. Перезалить .mmdb через `geoipupdate` если был corrupted
3. Включить kill-switch на сервере: `GEO_AUTO_DETECT_ENABLED=true` (либо
   `app.geo.auto-detect-enabled: true` в Lockbox) + restart Spring Boot
4. На фронте: `NEXT_PUBLIC_GEO_AUTO_DETECT_ENABLED=true` + redeploy
5. 10% canary через Yandex Cloud ALB weighted target group
6. Мониторить `geo.detection.fallback_count` 24 часа
7. Если canary OK — 50% → 100%

## Связанные документы

- `docs/runbooks/geoip-update.md` — refresh / install
- `docs/runbooks/geo-fallback-debugging.md` (в разработке) — частные кейсы misdetection
