#!/usr/bin/env bash
set -euo pipefail
# Quick diagnostic snapshot of the Qleex production environment.
# Usage: bash /opt/qleex/deploy/scripts/diag.sh

echo "====== Docker disk usage ======"
docker system df

echo ""
echo "====== Container status ======"
docker compose -f /opt/qleex/docker-compose.prod.yml ps

echo ""
echo "====== Backend logs (last 10 min) ======"
docker compose -f /opt/qleex/docker-compose.prod.yml logs --since 10m backend 2>&1 | tail -200

echo ""
echo "====== Frontend logs (last 10 min) ======"
docker compose -f /opt/qleex/docker-compose.prod.yml logs --since 10m frontend 2>&1 | tail -100

echo ""
echo "====== Memory ======"
free -m

echo ""
echo "====== Disk ======"
df -h /

echo ""
echo "====== Nginx status ======"
systemctl status nginx --no-pager | head -20

echo ""
echo "====== Nginx recent logs ======"
journalctl -u nginx --since "10 min ago" | tail -50

echo ""
echo "====== Backend health ======"
curl -fsS http://127.0.0.1:8080/actuator/health

echo ""
echo "====== HTTPS check ======"
curl -sI https://qleex.com | head -5
