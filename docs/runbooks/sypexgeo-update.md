# SypexGeo — обновление и устранение неполадок

## Что и зачем

Backend читает SxGeoCity.dat at startup → IP→geoname_id lookup. CityRegistry
маппит geoname → нашу запись города. .dat обновляется ежемесячно через cron;
файл публикуется sypexgeo.net (анонимный CDN, BSD license, без signup).

**Отличие от MaxMind:** мы съехали с MaxMind GeoLite2 потому что MaxMind
блокирует RU-регистрации (sanctions response с 2022). SypexGeo — RU-native
провайдер, выпускает данные публично, и наш парсер уже валидирует структуру
.dat'а строго — wrong magic / charset / type / size → REJECT при загрузке.

См. также:
- `docs/runbooks/geo-rollback.md` — экстренный откат
- `~/.claude/plans/wise-yawning-sundae.md` — full integration plan

## Первичная установка

```bash
# 1. Скопировать install + refresh скрипты на VM
scp deploy/scripts/install-sypexgeo.sh deploy/scripts/refresh-sypexgeo.sh \
    deploy@qleex.com:/tmp/
# 2. Выполнить bootstrap (apt + dirs + cron + initial download)
ssh deploy@qleex.com 'sudo bash /tmp/install-sypexgeo.sh'
# 3. Перезапустить backend чтобы он подгрузил .dat
ssh deploy@qleex.com 'sudo systemctl restart qleex-backend'
```

После установки — проверка:
```bash
ssh deploy@qleex.com '
  ls -la /etc/sypexgeo/SxGeoCity.dat
  ls -la /etc/cron.monthly/sypexgeo-update
  curl -s http://localhost:8080/actuator/health/sypexGeo | jq .
'
```

Ожидаемый health output:
```json
{
  "status": "UP",
  "details": {
    "loaded": true,
    "dbPath": "/etc/sypexgeo/SxGeoCity.dat",
    "builtAt": "2026-04-30T22:23:01Z",
    "ageHours": 192,
    "recordCount": 1877608,
    "fileSize": 22219230
  }
}
```

## Manual refresh (если cron сломался)

```bash
ssh deploy@qleex.com 'sudo /usr/local/sbin/refresh-sypexgeo.sh'
# Refresh сам валидирует magic/type/charset/size перед атомарным promote.
# При любой ошибке текущий .dat остаётся нетронутым.
sudo systemctl restart qleex-backend  # backend подхватит новый файл
```

Verify after refresh:
```bash
stat -c '%y %s' /etc/sypexgeo/SxGeoCity.dat            # mtime + size
curl -s http://localhost:8080/actuator/health/sypexGeo | jq .details.builtAt
# builtAt должен сдвинуться вперёд после restart
```

## Provider rollout phases

Текущее значение можно увидеть в Lockbox secret `qleex-prod-app-env`:
```bash
yc lockbox payload get e6q89e6ctrlgjcfu3e6r --key GEO_PROVIDER
```

| Phase | provider= | Описание |
|---|---|---|
| 1 | `header` (default) | nginx ngx_http_geoip2_module → header. SypexGeo лежит как shadow + parity metric, не используется как ответ. **Текущее prod-состояние Phase 1.** |
| 2 | `auto` | SypexGeo первым; на miss/error fallback на header. Включить когда `geo_detection_parity_total{result=match}/total > 95%` за ≥7 дней. |
| 3 | `sypexgeo` | Только SypexGeo. Header игнорируется. Включить когда Phase 2 стабилен ≥7 дней. После — отдельный PR удаляет nginx geoip2 block. |

Flip provider:
```bash
yc lockbox version add e6q89e6ctrlgjcfu3e6r \
    --payload '[{"key":"GEO_PROVIDER","text_value":"auto"}]'
sudo systemctl restart qleex-backend
```

Validation метрики в Grafana:
```promql
sum(rate(geo_detection_parity_total[1d])) by (result)
sum(rate(geo_detection_total[1d])) by (outcome, source)
sypexgeo_db_age_seconds
sypexgeo_db_loaded
sypexgeo_db_records
histogram_quantile(0.95, rate(sypexgeo_lookup_duration_seconds_bucket[5m]))
```

## Stale DB recovery (откат к `.previous`)

Если новый .dat корявый (хоть валидация прошла на структуру, но семантика
плохая — массовый misdetect или fallback spike):

```bash
ssh deploy@qleex.com '
  sudo cp /etc/sypexgeo/SxGeoCity.dat /etc/sypexgeo/SxGeoCity.dat.bad
  sudo cp /etc/sypexgeo/SxGeoCity.dat.previous /etc/sypexgeo/SxGeoCity.dat
  sudo systemctl restart qleex-backend
'
# Verify mtime сдвинулся обратно к last-good
stat -c '%y' /etc/sypexgeo/SxGeoCity.dat
```

После откатa — debug `.bad` файл локально, не throwing it away (полезно для
post-mortem).

## Health DOWN — что проверять

`actuator/health/sypexGeo` шлёт DOWN когда:
- `loaded=false` → файл не загрузился. Проверь startup-логи (`grep -i sypexgeo /var/log/qleex-backend/*.log`).
- `lastError` непустой → парсер отверг файл. Текст ошибки = причина (magic/type/charset/size/bounds).
- `ageHours > maxAgeDays * 24` → файл слишком старый. Cron не работал. Запусти manual refresh.

```bash
# Смотрим почему DOWN:
curl -s http://localhost:8080/actuator/health/sypexGeo | jq .

# Cron history:
sudo journalctl -t sypexgeo-update --since=2months -n 50

# Если cron сам не падал, но не запускался — anacron status:
sudo run-parts --test /etc/cron.monthly | grep sypexgeo
```

## Privacy notes

- IP не персистится. Cache key — HMAC-SHA-256 of IP (peppered with
  `OTP_PEPPER` или `GEO_CACHE_PEPPER`), TTL=24h.
- SypexGeo .dat — локальный файл, никаких сетевых запросов на каждый lookup.
- 152-ФЗ: см. `docs/legal/geo-data-handling.md` (если файл существует) или
  параграф в `/legal/privacy` фронта.
- License BSD: разрешено commercial use, attribution не требуется (но мы
  упоминаем в `/legal/privacy` посту).

## Disable SypexGeo entirely (emergency)

```bash
yc lockbox version add e6q89e6ctrlgjcfu3e6r \
    --payload '[{"key":"SYPEXGEO_ENABLED","text_value":"false"}]'
sudo systemctl restart qleex-backend
```

Эффект: `SypexGeoDatabase` bean не создаётся, `GeoIpResolver` работает
header-only независимо от `provider=`. Endpoint `/api/v1/public/cities/detect`
всё ещё работает.

## Связанные документы

- `deploy/scripts/install-sypexgeo.sh` — bootstrap (one-shot)
- `deploy/scripts/refresh-sypexgeo.sh` — refresh path (cron + manual)
- `docs/runbooks/geo-rollback.md` — emergency disable / provider flip
- `docs/runbooks/geoip-update.md` — legacy MaxMind path (DEPRECATED, kept until Phase 3)
