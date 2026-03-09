# Qleex Production Deploy Guide

## Checklist I16-A: VM Setup (один раз)

- [ ] Yandex Cloud VM: Ubuntu 22.04 LTS, 2 vCPU, 4 GB RAM, 40 GB SSD
- [ ] Static IP
- [ ] Установить Docker Engine + Docker Compose v2
- [ ] SSH hardening: `PasswordAuthentication no`, `PermitRootLogin no`
- [ ] UFW: allow 22, 80, 443; deny все остальное
- [ ] Создать `/opt/qleex`, скопировать файлы проекта
- [ ] `chmod 700 /opt/qleex/deploy/scripts/*.sh`
- [ ] `mkdir -p /var/www/certbot && chown -R www-data:www-data /var/www/certbot`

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
- [ ] Скопировать `deploy/nginx/qleex.conf` → `/etc/nginx/sites-available/qleex`
- [ ] `ln -s /etc/nginx/sites-available/qleex /etc/nginx/sites-enabled/qleex`
- [ ] `nginx -t && systemctl restart nginx`
- [ ] Получить сертификат:
  ```bash
  certbot --nginx -d qleex.com -d www.qleex.com -d master.qleex.com -d admin.qleex.com
  ```
- [ ] Проверить auto-renew: `systemctl status certbot.timer`

## Checklist I16-C: Secrets

- [ ] `cp docs/env.prod.example /opt/qleex/.env.prod`
- [ ] Заполнить все поля с маркером `# REQUIRED`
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

Frontend-specific secrets (environment **production**, frontend repo):

| Secret | Значение |
|--------|----------|
| `NEXT_PUBLIC_API_URL` | `https://qleex.com` |
| `NEXT_PUBLIC_CLIENT_HOST` | `qleex.com` |
| `NEXT_PUBLIC_MASTER_HOST` | `master.qleex.com` |
| `NEXT_PUBLIC_ADMIN_HOST` | `admin.qleex.com` |
| `NEXT_PUBLIC_CLIENT_URL` | `https://qleex.com` |
| `NEXT_PUBLIC_MASTER_URL` | `https://master.qleex.com` |
| `NEXT_PUBLIC_ADMIN_URL` | `https://admin.qleex.com` |
| `NEXT_PUBLIC_SENTRY_DSN` | (optional) |
| `NEXT_PUBLIC_GA` | (optional) |
| `NEXT_PUBLIC_TURNSTILE_SITE_KEY` | (optional) |

## Checklist I16-E: First Deploy

- [ ] GitHub → Actions → "Deploy — Backend to Production" → Run workflow
- [ ] GitHub → Actions → "Deploy — Frontend to Production" → Run workflow
- [ ] Проверить `deployments.log` на VM: `tail -f /opt/qleex/deployments.log`

## Checklist I16-F: Pre-launch

- [ ] Проверить миграции:
  ```bash
  docker compose -f docker-compose.prod.yml exec backend \
    curl -s localhost:8080/actuator/flyway | jq '.contexts[].flywayBeans[].migrations[-3:]'
  ```
- [ ] Seed admin:
  ```bash
  bash /opt/qleex/deploy/scripts/seed-admin.sh +79000000000 "Admin"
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

# Откатиться на предыдущий образ (backend)
cat /opt/qleex/.prev_backend_image
bash /opt/qleex/deploy/scripts/rollback.sh cr.yandex/<registry>/qleex-backend:<sha>

# Откатиться на предыдущий образ (frontend)
cat /opt/qleex/.prev_frontend_image
```

## Важно: Flyway и Rollback

**ROLLBACK КОНТЕЙНЕРА НЕ ОТКАТЫВАЕТ МИГРАЦИИ.**

Правило: все миграции должны быть backward-compatible.
Если нужно удалить колонку:
1. Деплой 1: убрать из кода (колонка в БД остаётся)
2. Деплой 2: `DROP COLUMN` в следующей миграции

Когда rollback **возможен**: изменения только в коде, без новых миграций.
Когда rollback **невозможен**: добавлены `NOT NULL` колонки без дефолта или удалены колонки, которые старый код читает.

Проверить статус Flyway:
```bash
docker compose -f docker-compose.prod.yml exec backend \
  curl -s localhost:8080/actuator/flyway | jq '.contexts[].flywayBeans[].migrations | map(select(.state != "SUCCESS"))'
```

## SSH Tunnel для Grafana

Grafana слушает только на `127.0.0.1:3001`. Доступ через SSH tunnel:

```bash
ssh -L 3001:127.0.0.1:3001 ubuntu@<VM_IP> -N
```

Затем открыть: http://localhost:3001 (логин: admin / `GRAFANA_PASSWORD` из `.env.prod`)

## Incident Quick Commands

```bash
# Статус контейнеров
docker compose -f /opt/qleex/docker-compose.prod.yml ps

# Логи последних 10 минут
docker compose -f /opt/qleex/docker-compose.prod.yml logs --since 10m backend | tail -200
docker compose -f /opt/qleex/docker-compose.prod.yml logs --since 10m frontend | tail -100

# Nginx
sudo nginx -t
sudo systemctl status nginx
sudo journalctl -u nginx --since "10 min ago" | tail -50

# Backend health (изнутри VM)
curl -fsS http://127.0.0.1:8080/actuator/health | jq .

# Дисковое пространство и Docker
docker system df
df -h /

# Полный диагностический дамп
bash /opt/qleex/deploy/scripts/diag.sh
```

## DB Connectivity Test

```bash
# Прочитать переменные
source /opt/qleex/.env.prod

# PostgreSQL (через psql)
PGPASSWORD="$DATABASE_PASSWORD" psql \
  "${DATABASE_URL#jdbc:}" \
  -U "$DATABASE_USERNAME" \
  -c "SELECT version();"

# Redis (если redis-cli установлен)
redis-cli -h "$REDIS_HOST" -p "$REDIS_PORT" --tls PING
```

## TLS Certificate

Сертификаты Let's Encrypt хранятся в `/etc/letsencrypt/live/qleex.com/`.

```bash
# Проверить без реального обновления
certbot renew --dry-run

# Форс-обновление если что-то сломано
certbot certonly --force-renewal --nginx \
  -d qleex.com -d www.qleex.com -d master.qleex.com -d admin.qleex.com

# Проверить срок действия
echo | openssl s_client -servername qleex.com -connect qleex.com:443 2>/dev/null \
  | openssl x509 -noout -dates
```

## Security Hardening Checklist

- [ ] YC Security Group: только порты 22, 80, 443 открыты извне
- [ ] UFW: `ufw allow 22 && ufw allow 80 && ufw allow 443 && ufw enable`
- [ ] fail2ban: `apt install fail2ban` (защита SSH от брутфорса)
- [ ] unattended-upgrades: `apt install unattended-upgrades && dpkg-reconfigure -plow unattended-upgrades`
- [ ] `/opt/qleex/.env.prod` имеет права `600`
- [ ] `/opt/qleex/yc-sa.json` имеет права `600`
- [ ] YC SA puller key ротируется раз в год
- [ ] `PermitRootLogin no` в `/etc/ssh/sshd_config`
- [ ] `PasswordAuthentication no` в `/etc/ssh/sshd_config`

## Disk Pressure

```bash
# Запустить вручную
bash /opt/qleex/deploy/scripts/prune.sh
```

Добавить в cron (`crontab -e`):

```cron
# Раз в неделю чистим старые образы Docker
0 3 * * 0 /opt/qleex/deploy/scripts/prune.sh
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
