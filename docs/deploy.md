# Qleex Production Deploy Guide

## Checklist I16-A: VM Setup (один раз)

- [ ] Yandex Cloud VM: Ubuntu 22.04 LTS, 2 vCPU, 4 GB RAM, 40 GB SSD
- [ ] Static IP
- [ ] Установить Docker Engine + Docker Compose v2
- [ ] SSH hardening: `PasswordAuthentication no`, `PermitRootLogin no`
- [ ] UFW: allow 22, 80, 443; deny все остальное
- [ ] Создать `/opt/qleex`, скопировать файлы проекта
- [ ] `chmod 700 /opt/qleex/scripts/*.sh`

```bash
# Docker Engine (Ubuntu)
curl -fsSL https://get.docker.com | sh
usermod -aG docker $USER
# Logout + login, then verify:
docker compose version
```

## YCR Auth на VM (один раз)

1. Создать сервисный аккаунт с ролью `container-registry.images.puller`
2. Получить JSON ключ:
   ```bash
   yc iam key create --service-account-name=qleex-puller -o yc-sa.json
   ```
3. Скопировать на VM:
   ```bash
   scp yc-sa.json ubuntu@<vm-ip>:/opt/qleex/yc-sa.json
   chmod 600 /opt/qleex/yc-sa.json
   ```

## Checklist I16-B: Nginx + SSL

- [ ] `apt install nginx certbot python3-certbot-nginx`
- [ ] Скопировать `nginx/qleex.conf` → `/etc/nginx/sites-available/qleex`
- [ ] `ln -s /etc/nginx/sites-available/qleex /etc/nginx/sites-enabled/qleex`
- [ ] `nginx -t && systemctl restart nginx`
- [ ] Получить сертификат:
  ```bash
  certbot --nginx -d qleex.com -d www.qleex.com -d master.qleex.com -d admin.qleex.com
  ```
- [ ] Проверить auto-renew: `systemctl status certbot.timer`

## Checklist I16-C: Secrets

- [ ] `cp docs/env.prod.example /opt/qleex/.env.prod`
- [ ] Заполнить все обязательные поля (отмечены `<...>`)
- [ ] `chmod 600 /opt/qleex/.env.prod`

## Checklist I16-D: GitHub Secrets

Добавить в репо → Settings → Environments → **production**:

| Secret | Описание |
|--------|----------|
| `YCR_REGISTRY_ID` | ID реестра в YC |
| `YC_SA_JSON_CREDENTIALS` | JSON ключ SA (для push из CI) |
| `VM_HOST` | IP VM |
| `VM_USER` | SSH user (например `ubuntu`) |
| `VM_SSH_KEY` | Приватный SSH ключ |

## Checklist I16-E: First Deploy

- [ ] GitHub → Actions → "Deploy — Backend to Production" → Run workflow
- [ ] Проверить `deployments.log` на VM: `tail -f /opt/qleex/deployments.log`

## Checklist I16-F: Pre-launch

- [ ] Проверить миграции:
  ```bash
  docker compose -f docker-compose.prod.yml exec backend \
    curl -s localhost:8080/actuator/flyway | jq '.contexts[].flywayBeans[].migrations[-3:]'
  ```
- [ ] Seed admin:
  ```bash
  bash /opt/qleex/scripts/seed-admin.sh +79000000000 "Admin"
  ```
- [ ] Smoke test (см. ниже)
- [ ] Запустить мониторинг:
  ```bash
  docker compose -f docker-compose.prod.yml --profile monitoring up -d
  ```

## Smoke Test

```bash
# Backend health
curl -f http://127.0.0.1:8080/actuator/health

# HTTPS (с VM или снаружи)
curl -sI https://qleex.com        | grep "200 OK"
curl -sI https://master.qleex.com | grep "200 OK"
curl -sI https://admin.qleex.com  | grep "200 OK"

# Public API
curl -s https://qleex.com/api/v1/public/masters | jq .success
```

## Manual Rollback

```bash
# Посмотреть историю деплоев
tail -30 /opt/qleex/deployments.log

# Откатиться на конкретный образ
bash /opt/qleex/scripts/rollback.sh cr.yandex/<registry>/qleex-backend:<sha>
```

## Важно: Flyway и Rollback

**ROLLBACK КОНТЕЙНЕРА НЕ ОТКАТЫВАЕТ МИГРАЦИИ.**

Правило: все миграции должны быть backward-compatible.
Если нужно удалить колонку:
1. Деплой 1: убрать из кода (колонка в БД остаётся)
2. Деплой 2: `DROP COLUMN` в следующей миграции

## Disk Pressure

Добавить в cron (`crontab -e`):

```cron
# Раз в неделю чистим старые образы Docker
0 3 * * 0 docker image prune -af --filter "until=168h" >> /var/log/docker-prune.log 2>&1
```

## Systemd Autostart (рекомендуется)

```ini
# /etc/systemd/system/qleex.service
[Unit]
Description=Qleex Docker Compose
After=docker.service
Requires=docker.service

[Service]
Type=oneshot
RemainAfterExit=yes
WorkingDirectory=/opt/qleex
ExecStart=docker compose -f docker-compose.prod.yml up -d
ExecStop=docker compose -f docker-compose.prod.yml down

[Install]
WantedBy=multi-user.target
```

```bash
systemctl enable --now qleex
```

## Certbot Manual Renewal (если нужно)

```bash
# Webroot метод (если nginx уже настроен)
certbot certonly --webroot -w /var/www/certbot \
  -d qleex.com -d www.qleex.com -d master.qleex.com -d admin.qleex.com

# Проверить без реального выпуска
certbot renew --dry-run
```
