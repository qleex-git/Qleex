# Консервация прода и возврат из снапшота

Как временно погасить прод ради экономии и как вернуть его обратно.
Применено 2026-08-03: продакшен законсервирован (ВМ и диск удалены, снапшот +
статический IP сохранены).

## Что стоит денег в простое

| Ресурс | Работающий прод | Просто остановленная ВМ | Законсервированный (снапшот) |
|---|---|---|---|
| 4 vCPU (50 %) + 8 ГБ RAM | основная часть счёта | 0 | 0 |
| Диск 80 ГБ `network-ssd` | ~670 ₽/мес | ~670 ₽/мес | 0 (диск удалён) |
| Снапшот (~29 ГБ данных) | — | — | ~75 ₽/мес |
| Статический IP | ~110 ₽/мес | **~250 ₽/мес** | **~250 ₽/мес** |
| Registry + бакеты | десятки ₽ | столько же | столько же |
| **Итого** | **~4 400 ₽/мес** | ~900 ₽/мес | **~330 ₽/мес** |

Две вещи, которые важно понимать заранее:

1. **Остановленная ВМ не освобождает диск.** Плата за `network-ssd` идёт всегда,
   поэтому «просто остановить» экономит меньше половины счёта.
2. **Статический IP в простое стоит ДОРОЖЕ, чем в работе.** К почасовой плате за
   адрес добавляется плата за резервирование неактивного адреса. Это цена того,
   чтобы не менять DNS при возврате; уйти ниже ~250 ₽/мес можно только отказавшись
   от адреса.

Цены оценочные — точные суммы смотреть в консоли Yandex Cloud, CLI биллинга под
сервисным аккаунтом недоступен.

## Консервация

Порядок важен: сначала бэкап, потом чистая остановка, потом снапшот, и только
после подтверждённой готовности снапшота — удаление.

```bash
# 1. Свежий холодный бэкап БД (страховка, независимая от снапшота диска)
ssh -i ~/.ssh/qleex_prod ubuntu@<IP> \
  'cd /opt/qleex && ./deploy/scripts/run-with-env.sh .env.prod ./deploy/scripts/backup-cold.sh'

# 2. Корректно погасить сервисы — Postgres должен закрыться сам, а не по питанию.
#    ВНИМАНИЕ: обычный `down` НЕ трогает контейнеры под профилями (мониторинг,
#    pgadmin) — их надо гасить явно, иначе останутся работать.
ssh -i ~/.ssh/qleex_prod ubuntu@<IP> 'cd /opt/qleex && \
  docker compose --env-file .env.prod -f docker-compose.prod.yml down --timeout 60 && \
  docker compose --env-file .env.prod -f docker-compose.prod.yml \
    --profile monitoring --profile tools down --timeout 30 && sync'

# 3. Остановить ВМ и снять снапшот
yc compute instance stop <INSTANCE_ID>
yc compute snapshot create --disk-id <BOOT_DISK_ID> --name qleex-prod-vm-boot-<YYYYMMDD>

# 4. ТОЛЬКО после status=READY у снапшота — удалить ВМ (диск уходит вместе с ней)
yc compute snapshot get <SNAPSHOT_ID> --format json | jq -r .status   # ждём READY
yc compute instance delete <INSTANCE_ID>

# 5. Убедиться, что статический адрес остался зарезервированным
yc vpc address list        # qleex-prod-static → RESERVED=true, USED=false
```

Загрузочный диск **нельзя отсоединить и оставить** — он неотделим от ВМ, поэтому
консервация всегда означает удаление самой машины. Возврат — создание новой ВМ.

## Возврат

```bash
# 1. Диск из снапшота (тип и размер как были)
yc compute disk create --name qleex-prod-vm-boot \
  --source-snapshot-name qleex-prod-vm-boot-<YYYYMMDD> \
  --type network-ssd --size 80 --zone ru-central1-a

# 2. ВМ с этим диском и прежним статическим адресом
yc compute instance create --name qleex-prod-vm --zone ru-central1-a \
  --cores 4 --core-fraction 50 --memory 8 \
  --use-boot-disk disk-name=qleex-prod-vm-boot \
  --network-interface subnet-name=<SUBNET>,nat-ip-version=ipv4,nat-address=93.77.185.139 \
  --ssh-key ~/.ssh/qleex_prod.pub

# 3. Поднять сервисы
ssh -i ~/.ssh/qleex_prod ubuntu@93.77.185.139 'cd /opt/qleex && \
  docker compose --env-file .env.prod -f docker-compose.prod.yml up -d'
```

Что НЕ нужно делать при возврате, потому что адрес сохранён: менять A-записи в
Cloudflare, перевыпускать TLS-сертификаты, трогать секреты, DNS почты (SPF/DKIM/DMARC
и MX не зависят от адреса ВМ).

Что нужно проверить после возврата:

- `docker login` в `cr.yandex` — IAM-токен из metadata-сервиса живёт ~12 ч, cron
  `qleex-docker-auth` обновит его сам, но первый `pull` после долгого простоя,
  скорее всего, потребует ручного обновления;
- cron-задания (`/etc/cron.d/qleex-*`) — они на диске, значит переживут снапшот;
- дата и свежесть бэкапа: `check-backup-freshness.sh` после простоя покажет
  `critical` — это ожидаемо, отработает первый же ночной прогон.

## Крайний вариант экономии

Если нужно дешевле ~330 ₽/мес — придётся отдать статический IP (`yc vpc address
delete`). Тогда остаются только снапшот и бакеты, порядка 80 ₽/мес, а при возврате
добавляется правка A-записей в Cloudflare (5 минут; сертификаты Let's Encrypt
перевыпустятся автоматически).
