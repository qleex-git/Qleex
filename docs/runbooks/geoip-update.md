# GeoIP (MaxMind) — обновление и устранение неполадок

> **DEPRECATED** на 2026-05-08. MaxMind заблокировал RU-регистрации
> (sanctions response с 2022) — мы не можем получить `MAXMIND_LICENSE_KEY`.
> Активный путь — **SypexGeo**, см. [`sypexgeo-update.md`](./sypexgeo-update.md).
> Этот документ остаётся как reference на nginx geoip2-module-based path,
> который удалится в Phase 3 cleanup PR после валидации SypexGeo за ≥7 дней.

## Что и зачем

Nginx на edge'е резолвит client IP → city через MaxMind GeoLite2-City.mmdb,
ставит результат в headers `X-Geo-City-GeonameId` / `X-Geo-City-Name` /
`X-Geo-Country` для backend. Backend → Redis-cache → CityRegistry. Frontend
получает SSR-город без flash.

`.mmdb` обновляется еженедельно через cron `/etc/cron.weekly/geoipupdate`
(установлен `deploy/scripts/install-geoip.sh`). MaxMind License Key — в
Yandex Lockbox под именем `MAXMIND_LICENSE_KEY` + `MAXMIND_ACCOUNT_ID`.

## Первичный setup

```bash
# 1. Зарегистрироваться на https://maxmind.com (free GeoLite2 account)
# 2. Получить Account ID + License Key в админке
# 3. Положить в Yandex Lockbox:
yc lockbox secret create maxmind \
    --description "MaxMind GeoLite2 free tier credentials" \
    --payload '[{"key":"account_id","text_value":"<id>"},{"key":"license_key","text_value":"<key>"}]'
# 4. На prod-VM:
export MAXMIND_ACCOUNT_ID=<id>
export MAXMIND_LICENSE_KEY=<key>
sudo bash deploy/scripts/install-geoip.sh
```

## Manual refresh (если cron failed)

```bash
sudo geoipupdate -v
sudo nginx -s reload  # auto_reload подхватит и без reload в течение 60m
```

## Verification

Заголовок ставится только в proxy_pass запросах (на backend), не в response.
Проверить можно через backend-side echo:

```bash
# 1. SSH на prod
ssh deploy@qleex
# 2. Watch the access log + filter for X-Geo-* in upstream request
sudo tail -f /var/log/nginx/access.log
# Or hit a backend echo endpoint:
curl -s https://qleex.com/api/v1/public/cities/detect \
    -H 'User-Agent: geoip-runbook' \
    | jq .
# Expected: {"cityId":"moscow","name":"Москва","source":"GEOIP","confidence":"HIGH",...}
```

В Spring Boot logs ищем `geo.detection.geoip_success_rate` — должно быть
≥70% после прогрева кеша.

## Файл устарел / не обновляется

```bash
# Возраст файла:
stat -c '%y' /etc/nginx/geoip/GeoLite2-City.mmdb
# Должно быть < 14 дней. Если старше — cron сломался.

# Проверить cron:
sudo journalctl -u cron -n 50 | grep geoipupdate
# Или syslog:
sudo grep geoipupdate /var/log/syslog | tail -20
```

Типичные причины fail:
1. Истёк/отозван MaxMind License Key → обновить в Lockbox + `/etc/GeoIP.conf`
2. `geoipupdate` бинарь не найден → `apt-get install geoipupdate`
3. `/etc/nginx/geoip/` directory missing → `sudo install -d -m 0755 /etc/nginx/geoip`
4. Quota exceeded (free tier = 30 запросов/24h) — на практике никогда; weekly cron делает 1 запрос

## Disable GeoIP module (rollback)

При критической поломке (nginx не стартует, backend не получает headers):

```bash
# 1. В qleex.conf закомментировать блок `geoip2 { ... }` И все proxy_set_header X-Geo-* строки.
# 2. Test + reload:
sudo nginx -t && sudo systemctl reload nginx
# 3. Backend упадёт на fallback Moscow для всех новых пользователей (cookie-обладатели не пострадают).
```

После rollback feature flag `app.geo.auto-detect-enabled = false` (либо
env-var `GEO_AUTO_DETECT_ENABLED=false`) через Yandex Lockbox + restart
Spring Boot — это уберёт `/detect` endpoint вообще (`@ConditionalOnProperty`
снимает контроллер с регистрации).

Property name — kebab-case **`auto-detect-enabled`** (один ключ под `app.geo`).
НЕ `app.geo.auto-detect.enabled` (это другой путь — Spring relaxed binding
не маппит между ними).

## Privacy notes

- IP-адрес НЕ персистится. MaxMind работает локально (`.mmdb` файл, не сетевой
  запрос). Backend хранит только Redis-cache key `geo:<sha256(ip)>` TTL=24h.
- Лицензия GeoLite2 — CC BY-SA 4.0 + sign-up. Никаких prepaid обязательств.
- 152-ФЗ: см. `docs/legal/geo-data-handling.md`.

## Связанные документы

- `docs/runbooks/geo-fallback-debugging.md` — «пользователь видит не свой город»
- `docs/runbooks/geo-rollback.md` — emergency disable
- `deploy/scripts/install-geoip.sh` — bootstrap script
- `deploy/nginx/qleex.conf` — Nginx конфиг с `geoip2` блоком
