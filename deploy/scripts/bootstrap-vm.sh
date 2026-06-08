#!/usr/bin/env bash
#
# bootstrap-vm.sh — one-shot prod VM provisioning.
#
# Drives Track A9 + A10 of the launch sequence (see infra-plan.md):
#   - Verify env (Ubuntu, expected SA attached, repo dir writeable)
#   - Install Docker + Compose plugin if missing
#   - Install yc CLI if missing (SA auth resolves via metadata server)
#   - Clone Qleex repo to /opt/qleex (or fast-forward if already there)
#   - Render .env.prod from Lockbox via fetch-secrets.sh
#   - Pull images and start docker-compose stack
#   - Wait for /actuator/health to return UP
#
# Idempotent — re-running on a bootstrapped VM is safe; everything
# either skips (already done) or no-ops (already up). Use this for
# the first stand-up AND for clean rebuilds after VM rebake.
#
# What this DOES NOT do (separate steps):
#   - TLS certificate issuance — that's `cert-bootstrap.sh` (TODO)
#   - Cold-backup cron install — that's `install-backup-cold.sh` (TODO)
#   - Smoke test — run `bash deploy/scripts/smoke-test.sh` afterwards
#
# Pre-conditions (Track A6 must be applied first):
#   - VM provisioned by Terraform with the runtime SA attached
#   - SA has lockbox.payloadViewer on `qleex-prod-app-env`
#   - VM external IP is in DNS (Track A7) — needed only for TLS later
#
# Usage:
#   sudo bash deploy/scripts/bootstrap-vm.sh
#   sudo bash deploy/scripts/bootstrap-vm.sh --env staging
#   sudo bash deploy/scripts/bootstrap-vm.sh --skip-images   # skip docker pull (offline rebake)
#   sudo bash deploy/scripts/bootstrap-vm.sh --no-up         # provision but don't start the stack

set -euo pipefail

ENV_NAME=prod
QLEEX_DIR=/opt/qleex
# Private repo → clone over SSH with a read-only deploy key staged on the VM
# (org-level deploy keys enabled + key added 2026-06-08; place the matching
# private key at $QLEEX_DEPLOY_KEY — see go-live-remaining-2026-06.md).
# Override with an https-token URL if ever needed.
QLEEX_REPO="${QLEEX_REPO:-git@github.com:qleex-git/Qleex.git}"
SKIP_IMAGES=false
NO_UP=false

while [ $# -gt 0 ]; do
  case "$1" in
    --env)         ENV_NAME="$2"; shift 2 ;;
    --skip-images) SKIP_IMAGES=true; shift ;;
    --no-up)       NO_UP=true; shift ;;
    -h|--help)
      sed -n '1,/^set -euo/p' "$0" | sed 's/^# \{0,1\}//' | head -n -2
      exit 0
      ;;
    *)
      echo "ERROR: unknown arg $1" >&2
      exit 2
      ;;
  esac
done

case "$ENV_NAME" in
  prod|staging) ;;
  *) echo "ERROR: --env must be prod or staging" >&2; exit 2 ;;
esac

log() { printf '\033[1;36m[bootstrap-vm]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[bootstrap-vm WARN]\033[0m %s\n' "$*" >&2; }

# ── 1. Environment sanity ─────────────────────────────────────────────
if [ "$(id -u)" -ne 0 ]; then
  echo "ERROR: must run as root (try: sudo bash $0)" >&2
  exit 2
fi

if [ ! -f /etc/os-release ]; then
  echo "ERROR: /etc/os-release missing — not a standard Linux?" >&2
  exit 2
fi
# shellcheck disable=SC1091
. /etc/os-release
case "$ID" in
  ubuntu|debian) ;;
  *) warn "Untested distro $ID — apt-get assumed below; may need adjustment." ;;
esac

log "Distro: $PRETTY_NAME"

# ── 2. Docker + Compose plugin ────────────────────────────────────────
if command -v docker >/dev/null 2>&1; then
  log "Docker already installed: $(docker --version)"
else
  log "Installing Docker via get.docker.com…"
  curl -fsSL https://get.docker.com -o /tmp/get-docker.sh
  sh /tmp/get-docker.sh
  rm -f /tmp/get-docker.sh
fi

# Add deploy user (ubuntu by default) to docker group so non-root can
# `docker compose ps`. This DOES grant root-equivalent on the host —
# acceptable for single-VM ops; tighten when migrating to multi-tenant.
DEPLOY_USER="${SUDO_USER:-ubuntu}"
if ! getent group docker | grep -q "\b${DEPLOY_USER}\b"; then
  log "Adding $DEPLOY_USER to docker group (re-login required for it to take effect)"
  usermod -aG docker "$DEPLOY_USER"
fi

# Ensure compose v2 plugin is present (get.docker.com installs it on
# fresh systems; old VMs may have docker-compose-v1 only).
if ! docker compose version >/dev/null 2>&1; then
  log "Installing docker-compose-plugin…"
  apt-get update -qq
  apt-get install -y -qq docker-compose-plugin
fi
log "Compose: $(docker compose version --short)"

# ── 3. yc CLI ─────────────────────────────────────────────────────────
if ! command -v yc >/dev/null 2>&1; then
  log "Installing yc CLI…"
  # Official one-liner installer — drops binary in $HOME/yandex-cloud (=/root here).
  curl -fsSL https://storage.yandexcloud.net/yandexcloud-yc/install.sh | bash
fi
# Publish yc where the deploy user can reach it. A SYMLINK into /root is useless:
# /root is mode 0700, so `sudo -u "$DEPLOY_USER"` can't traverse it and
# `command -v yc` reports "Missing required tool: yc" inside fetch-secrets.sh.
# Copy the standalone Go binary instead (idempotent — also repairs prior symlink runs).
if [ -x /root/yandex-cloud/bin/yc ]; then
  install -m 0755 /root/yandex-cloud/bin/yc /usr/local/bin/yc
fi
log "yc CLI ready: $(yc version | head -n1)"

# Sanity: SA auth via metadata server. If this fails, the VM has no
# SA attached or its SA lacks scopes — Terraform module/vm/main.tf is
# the place to fix.
if ! yc compute instance get-from-metadata --help >/dev/null 2>&1; then
  warn "yc CLI present but 'compute instance get-from-metadata' not available — old version?"
fi

# ── 4. Repo checkout at /opt/qleex ────────────────────────────────────
mkdir -p "$(dirname "$QLEEX_DIR")"
chown "$DEPLOY_USER:$DEPLOY_USER" "$(dirname "$QLEEX_DIR")"

# When QLEEX_REPO is an SSH URL, authenticate the clone/fetch with the read-only
# deploy key and pin github.com's host key. Plain (https) URLs are used as-is.
GIT_SSH_COMMAND=""
if [[ "$QLEEX_REPO" == git@* || "$QLEEX_REPO" == ssh://* ]]; then
  QLEEX_DEPLOY_KEY="${QLEEX_DEPLOY_KEY:-/home/$DEPLOY_USER/.ssh/qleex_repo_deploy}"
  if [ ! -f "$QLEEX_DEPLOY_KEY" ]; then
    echo "ERROR: SSH clone needs the read-only deploy key at $QLEEX_DEPLOY_KEY (not found)." >&2
    echo "Stage it on the VM first — see docs/runbooks/go-live-remaining-2026-06.md (deploy-key step)." >&2
    exit 1
  fi
  sudo -u "$DEPLOY_USER" mkdir -p "/home/$DEPLOY_USER/.ssh"
  sudo -u "$DEPLOY_USER" sh -c "ssh-keyscan -t ed25519 github.com 2>/dev/null >> /home/$DEPLOY_USER/.ssh/known_hosts; sort -u /home/$DEPLOY_USER/.ssh/known_hosts -o /home/$DEPLOY_USER/.ssh/known_hosts"
  GIT_SSH_COMMAND="ssh -i $QLEEX_DEPLOY_KEY -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new"
fi

run_git() {
  if [ -n "$GIT_SSH_COMMAND" ]; then
    sudo -u "$DEPLOY_USER" env GIT_SSH_COMMAND="$GIT_SSH_COMMAND" git "$@"
  else
    sudo -u "$DEPLOY_USER" git "$@"
  fi
}

if [ -d "$QLEEX_DIR/.git" ]; then
  log "Repo present at $QLEEX_DIR — fast-forwarding…"
  run_git -C "$QLEEX_DIR" fetch --quiet
  run_git -C "$QLEEX_DIR" pull --ff-only --quiet
else
  log "Cloning $QLEEX_REPO → $QLEEX_DIR…"
  run_git clone --quiet "$QLEEX_REPO" "$QLEEX_DIR"
fi

cd "$QLEEX_DIR"

# ── 5. Render .env.prod from Lockbox ─────────────────────────────────
log "Fetching secrets from Lockbox (env=$ENV_NAME)…"
sudo -u "$DEPLOY_USER" bash deploy/scripts/fetch-secrets.sh --env "$ENV_NAME" --check || {
  warn "Pre-flight Lockbox check failed — secret may be missing or SA lacks payloadViewer."
  warn "Continuing to writeout step which will give a clearer error."
}
sudo -u "$DEPLOY_USER" bash deploy/scripts/fetch-secrets.sh --env "$ENV_NAME"

ENV_FILE="$QLEEX_DIR/.env.$ENV_NAME"
if [ ! -s "$ENV_FILE" ]; then
  echo "ERROR: $ENV_FILE missing or empty after fetch-secrets.sh" >&2
  exit 1
fi

# Sanity: BACKEND_IMAGE must be set or `docker compose` fails on first
# substitution. fetch-secrets.sh writes the Lockbox payload verbatim,
# so a missing key here means the Lockbox version was incomplete.
if ! grep -q '^BACKEND_IMAGE=' "$ENV_FILE"; then
  warn "BACKEND_IMAGE not set in $ENV_FILE — docker compose will fail."
  warn "Add it to the Lockbox payload (e.g. cr.yandex/<reg>/qleex-backend:<sha>)."
fi

# ── 5b. Container Registry auth ───────────────────────────────────────
# Private backend/frontend images live in cr.yandex. The deploy user
# authenticates with an IAM token from the attached SA, fetched straight from
# the instance metadata server. We deliberately avoid `yc container registry
# configure-docker`: its docker-credential-yc helper requires a named yc profile
# ("default"), which a metadata-only VM has none of — configuring it breaks even
# plain `docker login`. Token is valid ~12h; re-running bootstrap refreshes it.
log "Authenticating Docker to cr.yandex via SA metadata token…"
CR_TOKEN=$(curl -sf -H 'Metadata-Flavor: Google' \
  http://169.254.169.254/computeMetadata/v1/instance/service-accounts/default/token \
  | jq -r '.access_token')
if [[ -n "$CR_TOKEN" && "$CR_TOKEN" != "null" ]]; then
  printf '%s' "$CR_TOKEN" | sudo -u "$DEPLOY_USER" docker login --username iam --password-stdin cr.yandex >/dev/null \
    && log "cr.yandex login OK" \
    || warn "cr.yandex docker login failed — private image pulls will 401."
else
  warn "Could not obtain SA IAM token from metadata — private image pulls will 401."
fi

# ── 6. Pull + up ──────────────────────────────────────────────────────
COMPOSE_FILE="docker-compose.${ENV_NAME}.yml"
[ -f "$COMPOSE_FILE" ] || COMPOSE_FILE="docker-compose.prod.yml"
log "Using compose file: $COMPOSE_FILE"

if [ "$SKIP_IMAGES" = "false" ]; then
  log "docker compose pull…"
  sudo -u "$DEPLOY_USER" docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" pull
fi

if [ "$NO_UP" = "true" ]; then
  log "Skipping docker compose up (per --no-up). VM is provisioned."
  log "Next: docker compose --env-file $ENV_FILE -f $COMPOSE_FILE up -d"
  exit 0
fi

log "docker compose up -d…"
sudo -u "$DEPLOY_USER" docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" up -d

# ── 7. Health wait ────────────────────────────────────────────────────
# Use the existing wait-health.sh helper — it polls /actuator/health
# with a sane timeout and exits non-zero on persistent failure.
if [ -x deploy/scripts/wait-health.sh ]; then
  log "Waiting for backend health…"
  # wait-health.sh needs <url> [timeout]. Backend publishes 127.0.0.1:8080.
  # Allow 180s: cold JVM boot + Flyway + JPA metamodel can take ~60-90s.
  sudo -u "$DEPLOY_USER" bash deploy/scripts/wait-health.sh http://127.0.0.1:8080/actuator/health 180 || {
    warn "Health check timed out. Inspect: docker compose logs backend"
    exit 1
  }
fi

# ── 8. Image retention ────────────────────────────────────────────────
# Keep current (running) + 2 previous per qleex service; prune older + dangling.
# The VM's local images are the instant-rollback path (point the env-file at the
# old SHA + `docker compose up -d`, no registry pull). 3 deep is enough and costs
# ~1 GB. Runs ONLY after the health check passes above, so a broken deploy can
# never delete the last-good rollback image. `docker rmi` also refuses to remove
# an image backing a running container, so the running set is doubly protected.
log "Pruning old images (keep current + 2 previous per service)…"
RUNNING_IMAGES=$(sudo -u "$DEPLOY_USER" docker ps --format '{{.Image}}')
for _repo in qleex-frontend qleex-backend; do
  sudo -u "$DEPLOY_USER" docker images "cr.yandex/*/$_repo" --format '{{.Repository}}:{{.Tag}}' \
    | tail -n +4 | while read -r _img; do
      printf '%s\n' "$RUNNING_IMAGES" | grep -qxF "$_img" || \
        sudo -u "$DEPLOY_USER" docker rmi "$_img" >/dev/null 2>&1 || true
    done
done
sudo -u "$DEPLOY_USER" docker image prune -f >/dev/null 2>&1 || true

log "✓ VM bootstrap complete."
log ""
log "Next steps:"
log "  1. TLS:        bash deploy/scripts/cert-bootstrap.sh   (TODO — manual certbot for now)"
log "  2. Backups:    bash deploy/scripts/install-backup-cold.sh   (TODO)"
log "  3. Smoke test: bash deploy/scripts/smoke-test.sh --base-url https://qleex.com --strict"
