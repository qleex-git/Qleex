# Geo detection — emergency rollback

Откат geo-detection при инциденте: misdetection в large scale, GeoLite2.mmdb
corrupted, MaxMind License Key revoked, либо subtle middleware bug.

## Когда применять

- Метрика `geo.detection.fallback_count > 50%` дольше 30 минут
- Conversion drop > 10% после rollout этой фичи
- 5xx spike на `/api/v1/public/cities/detect`
- Поток пользовательских жалоб «не мой город»
- Audit-event `GEO_RATE_LIMIT_EXCEEDED` всплеск (DDoS на endpoint)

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

Если bug в .mmdb или Nginx:

```bash
ssh deploy@qleex
# Закомментировать `geoip2 { … }` блок и все proxy_set_header X-Geo-* в qleex.conf
sudo nano /etc/nginx/qleex.conf
# Или быстрее — load_module комментим, header'ы перестают ставиться:
sudo sed -i 's|^load_module modules/ngx_http_geoip2_module.so;|# &|' /etc/nginx/qleex.conf
sudo nginx -t && sudo systemctl reload nginx
```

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
3. 10% canary через Yandex Cloud ALB weighted target group
4. Мониторить `geo.detection.fallback_count` 24 часа
5. Если canary OK — 50% → 100%

## Связанные документы

- `docs/runbooks/geoip-update.md` — refresh / install
- `docs/runbooks/geo-fallback-debugging.md` (в разработке) — частные кейсы misdetection
