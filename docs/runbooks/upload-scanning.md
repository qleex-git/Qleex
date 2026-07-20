# Antivirus for uploads (G13)

Состояние: **код готов, сканер выключен.** `app.uploads.scan.enabled=false` по умолчанию,
активный бин — `NoopUploadScanner`, вердикт `Skipped`. Ничего не «проверяется молча».

## Что вообще попадает под сканирование

Единственная точка, где бэкенд получает байты пользователя, — импорт клиентской базы
(`POST /api/v1/app/masters/me/clients/import/{inspect,preview,commit}`). Фото идут **мимо**
бэкенда: presigned URL → S3, затем `S3ImageMagicBytesValidator` по magic bytes при attach и
пересжатие в `ImageProcessingHandler`. Пересжатие уничтожает вложенную полезную нагрузку
надёжнее, чем сигнатурный скан, поэтому подключать к нему ещё и clamd — симметрия ради
симметрии, а не защита.

## Почему clamd не стоит на прод-VM сегодня

Прод — **одна VM, 4 ядра / 8 ГБ** (`infra/terraform/environments/prod/main.tf:156-157`), и на
ней уже живут backend, frontend, postgres, redis, prometheus, alertmanager, grafana, loki,
promtail, pgadmin (`docker-compose.prod.yml`). `clamd` держит базу сигнатур в памяти —
это ~1.2–2 ГБ RSS в покое, плюс `freshclam` на обновлениях. Это не «ещё один контейнер»,
а самый прожорливый процесс на машине после JVM и Postgres.

Поэтому решение: **код есть, включение — вопрос инфраструктуры**, а не следующего релиза.
Разумные варианты, когда дойдут руки:

1. отдельная маленькая VM с clamd, доступная только из внутренней сети (`UPLOAD_SCAN_HOST`);
2. управляемый сервис сканирования, если появится у провайдера;
3. вертикальный апгрейд текущей VM до 16 ГБ — самый дешёвый по трудозатратам, самый дорогой
   по деньгам.

## Что уже защищает импорт без антивируса

Не «ничего», и это важно при оценке приоритета:

- файл **не сохраняется**: `spring.servlet.multipart.file-size-threshold` (12MB) больше
  `max-request-size` (12MB) ⇒ multipart никогда не спуливается в файл; пин в
  `MultipartStaysInMemoryTest`;
- файл никогда не исполняется, не отдаётся обратно и не кладётся в S3;
- xlsx/xls читаются только через `DataFormatter` — ни формулы, ни VBA не вычисляются;
- zip-бомбы: `ZipSecureFile.setMaxEntrySize` (64 МБ на запись) + `IOUtils.setByteArrayMaxOverride`
  + POI min-inflate-ratio; общий кап входа 10 МБ / 10 000 строк / 64 колонки;
- на всём пути импорта — rate-limit (`csv_import` 10/ч, `csv_import_dryrun` 60/ч, fail-closed).

Остаточный риск — эксплойт в самом парсере и, практичнее, мастер, который сам не знает, что
таскает заражённый файл.

## Как включить

```bash
# .env.prod (Lockbox)
UPLOAD_SCAN_ENABLED=true
UPLOAD_SCAN_HOST=clamav        # хост с clamd
UPLOAD_SCAN_PORT=3310
UPLOAD_SCAN_FAIL_CLOSED=true   # см. ниже
```

Проверка после включения:

```bash
# EICAR — безопасная тестовая строка, её обязан ловить любой сканер
printf 'X5O!P%%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*' > /tmp/eicar.csv
# загрузить через визард импорта → ожидаем 409 с текстом «антивирус нашёл в нём угрозу»
# и строку UPLOAD_REJECTED_INFECTED в аудите
```

Метрика: `uploads_scan_total{outcome="clean|infected|unavailable|skipped",context="client-import"}`.
Разумный алерт — рост `unavailable`: при `fail-closed=true` это означает, что импорт лежит.

## fail-closed vs fail-open

`UPLOAD_SCAN_FAIL_CLOSED=true` (по умолчанию при включённом сканере): если clamd не ответил,
загрузка отклоняется. Пообещав мастерам проверку, тихо пропустить непроверенный файл — худший
из двух отказов. Временно переключить в `false` имеет смысл только чтобы пережить аварию clamd,
и обязательно вернуть обратно: `Unavailable` и `Skipped` — намеренно разные вердикты, и только
первый умеет блокировать.
