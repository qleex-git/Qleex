#!/usr/bin/env bash
#
# cert-bootstrap.sh — install nginx + Let's Encrypt TLS for the host.
#
# Drives Track A11 (TLS issuance) of the launch sequence (see infra-plan.md).
# Replaces the manual `certbot --nginx -d qleex.com -d ...` step with an
# idempotent installer that handles the chicken-and-egg between nginx
# config (referencing certs) and certbot (needing a running nginx for
# the ACME HTTP-01 challenge).
#
# Sequence:
#   1. apt install nginx + certbot + plugins (skip if present)
#   2. Drop a MINIMAL HTTP-only nginx config that exposes
#      `/.well-known/acme-challenge/` from /var/www/certbot — enough
#      for certbot to complete the HTTP-01 challenge
#   3. systemctl start/reload nginx so step 2 is live
#   4. certbot certonly --webroot for each --domain (multiple flags OK)
#   5. Install the FULL hardened nginx config from
#      `deploy/nginx/qleex.conf.hardened` (now references certs that exist)
#   6. nginx -t and reload
#   7. Verify certbot.timer is enabled (Ubuntu's package post-install
#      sets this; we just confirm)
#
# Idempotent — safe to re-run after partial failure or for adding new
# domains.
#
# Usage:
#   sudo bash deploy/scripts/cert-bootstrap.sh                          # default set: 7 qleex.com hosts + qleex.ru/www.qleex.ru (2 certs)
#   sudo bash deploy/scripts/cert-bootstrap.sh --domain example.com     # override default set entirely with explicit hosts
#   sudo bash deploy/scripts/cert-bootstrap.sh --email ops@qleex.com    # ACME contact
#   sudo bash deploy/scripts/cert-bootstrap.sh --staging                # use Let's Encrypt staging API (test runs)
#   sudo bash deploy/scripts/cert-bootstrap.sh --skip-final-config      # leave minimal HTTP-only nginx in place (testing)
#
# Pre-requisites:
#   - bootstrap-vm.sh has run
#   - DNS A records for every --domain point at THIS VM's external IP
#     (verify: dig <domain> A → expect VM IP). certbot will fail
#     loudly and clearly if any domain doesn't resolve.
#
# Exit codes:
#   0  — TLS issued for all requested domains, nginx reloaded
#   1  — certbot or nginx error (look at /var/log/letsencrypt/letsencrypt.log)
#   2  — usage error / missing pre-condition

set -euo pipefail

DEFAULT_DOMAINS=(
  qleex.com
  www.qleex.com
  api.qleex.com
  master.qleex.com
  admin.qleex.com
  support.qleex.com
  mta-sts.qleex.com
  # qleex.ru zone — the hardened nginx (qleex.conf.hardened) hard-references
  # /etc/letsencrypt/live/qleex.ru/, so a no-arg run MUST issue this cert too
  # or `nginx -t` aborts the reload. Zone-grouping (see CERT_GROUPS below)
  # splits these into their own cert-name `qleex.ru`.
  qleex.ru
  www.qleex.ru
)

DOMAINS=()
EMAIL="ops@qleex.com"
STAGING_FLAG=""
SKIP_FINAL=false
QLEEX_DIR=/opt/qleex

while [ $# -gt 0 ]; do
  case "$1" in
    --domain) DOMAINS+=("$2"); shift 2 ;;
    --email)  EMAIL="$2"; shift 2 ;;
    --staging) STAGING_FLAG="--staging"; shift ;;
    --skip-final-config) SKIP_FINAL=true; shift ;;
    -h|--help)
      sed -n '1,/^set -euo/p' "$0" | sed 's/^# \{0,1\}//' | head -n -2
      exit 0
      ;;
    *) echo "ERROR: unknown arg $1" >&2; exit 2 ;;
  esac
done

if [ ${#DOMAINS[@]} -eq 0 ]; then
  DOMAINS=("${DEFAULT_DOMAINS[@]}")
fi

log() { printf '\033[1;36m[cert-bootstrap]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[cert-bootstrap WARN]\033[0m %s\n' "$*" >&2; }

# ── 1. Pre-flight ─────────────────────────────────────────────────────
if [ "$(id -u)" -ne 0 ]; then
  echo "ERROR: must run as root (try: sudo bash $0)" >&2
  exit 2
fi

if [ ! -f "$QLEEX_DIR/deploy/nginx/qleex.conf.hardened" ]; then
  echo "ERROR: $QLEEX_DIR/deploy/nginx/qleex.conf.hardened missing — run bootstrap-vm.sh first." >&2
  exit 2
fi

log "Domains: ${DOMAINS[*]}"
log "ACME email: $EMAIL"
[ -n "$STAGING_FLAG" ] && log "Mode: STAGING (test certs from Let's Encrypt staging — won't be trusted by browsers)"

# ── 2. Install nginx + certbot ────────────────────────────────────────
NEED_APT=""
for cmd in nginx certbot; do
  command -v "$cmd" >/dev/null 2>&1 || NEED_APT="$NEED_APT $cmd"
done

if [ -n "$NEED_APT" ]; then
  log "Installing:$NEED_APT + python3-certbot-nginx"
  apt-get update -qq
  # shellcheck disable=SC2086  # intentional word-splitting on space-separated list
  apt-get install -y -qq $NEED_APT python3-certbot-nginx
fi

# ── 3. Webroot for ACME ───────────────────────────────────────────────
install -d -o www-data -g www-data -m 0755 /var/www/certbot/.well-known/acme-challenge

# Static web root for the mta-sts.qleex.com vhost (serves the MTA-STS policy
# from /var/www/static/.well-known/mta-sts.txt — referenced by the _mta-sts DNS
# record). Without this the policy 404s and MTA-STS is silently inert.
if [ -f "$QLEEX_DIR/deploy/static/mta-sts.txt" ]; then
  install -d -m 0755 /var/www/static/.well-known
  install -m 0644 "$QLEEX_DIR/deploy/static/mta-sts.txt" /var/www/static/.well-known/mta-sts.txt
  log "installed MTA-STS policy → /var/www/static/.well-known/mta-sts.txt"
fi

# ── 4. Minimal HTTP-only nginx config to reach ACME challenges ───────
MINIMAL_CONF=/etc/nginx/sites-available/qleex-acme.conf
cat > "$MINIMAL_CONF" <<'EOF'
# Minimal HTTP-only config installed by cert-bootstrap.sh while
# certbot completes the ACME HTTP-01 challenge. Replaced by the full
# hardened config once certs are issued.
server {
  listen 80 default_server;
  listen [::]:80 default_server;
  server_name _;

  # Critical — certbot HTTP-01 challenge endpoint
  location /.well-known/acme-challenge/ {
    root /var/www/certbot;
    default_type "text/plain";
  }

  # Everything else: bounce to HTTPS once certs are in place. Until
  # then return 503 so curlers don't think the prod site is up.
  location / {
    return 503 "TLS bootstrap in progress\n";
    add_header Content-Type text/plain;
  }
}
EOF

# Disable any other site, enable just this one.
rm -f /etc/nginx/sites-enabled/default /etc/nginx/sites-enabled/qleex.conf
ln -sf "$MINIMAL_CONF" /etc/nginx/sites-enabled/qleex-acme.conf

if ! nginx -t; then
  echo "ERROR: nginx -t failed on minimal config." >&2
  exit 1
fi

if ! systemctl is-active --quiet nginx; then
  systemctl enable --now nginx
else
  systemctl reload nginx
fi
log "Minimal HTTP-only nginx live — ACME challenges reachable."

# ── 5. Issue certs via webroot ────────────────────────────────────────
# Loop: certbot can take many -d flags but failures are easier to
# diagnose one cert at a time. Group domains into a single cert per
# parent zone so renewal is atomic per-zone.
declare -A CERT_GROUPS
for d in "${DOMAINS[@]}"; do
  case "$d" in
    *.qleex.com|qleex.com) CERT_GROUPS[qleex.com]+=" $d" ;;
    *.qleex.ru|qleex.ru)   CERT_GROUPS[qleex.ru]+=" $d" ;;
    *) warn "Unknown zone for $d — issuing as standalone cert."
       CERT_GROUPS[$d]=" $d" ;;
  esac
done

for ZONE in "${!CERT_GROUPS[@]}"; do
  log "Issuing cert for zone $ZONE: ${CERT_GROUPS[$ZONE]}"

  # Build -d args
  D_ARGS=()
  for d in ${CERT_GROUPS[$ZONE]}; do
    D_ARGS+=(-d "$d")
  done

  # shellcheck disable=SC2086  # STAGING_FLAG intentionally splits to empty when not set
  certbot certonly \
    --webroot -w /var/www/certbot \
    --non-interactive \
    --agree-tos \
    --email "$EMAIL" \
    --cert-name "$ZONE" \
    $STAGING_FLAG \
    "${D_ARGS[@]}" \
    || {
      echo "ERROR: certbot failed for $ZONE." >&2
      echo "       Check /var/log/letsencrypt/letsencrypt.log + dig <domain> A." >&2
      exit 1
    }
done

# ── 5b. SSL include files ─────────────────────────────────────────────
# certbot's --webroot mode (unlike the --nginx installer) does NOT drop the
# recommended SSL options + dhparams into /etc/letsencrypt/. The hardened config
# includes both, so copy them from the certbot package data — the very same
# files the nginx plugin would install. Without this, nginx -t fails with
# `open() "/etc/letsencrypt/options-ssl-nginx.conf" failed`.
if [ ! -f /etc/letsencrypt/options-ssl-nginx.conf ]; then
  src=$(find /usr/lib/python3*/dist-packages/certbot_nginx -name options-ssl-nginx.conf 2>/dev/null | head -1)
  if [ -n "$src" ]; then install -m 0644 "$src" /etc/letsencrypt/options-ssl-nginx.conf; log "installed options-ssl-nginx.conf"
  else warn "options-ssl-nginx.conf not found — is python3-certbot-nginx installed?"; fi
fi
if [ ! -f /etc/letsencrypt/ssl-dhparams.pem ]; then
  src=$(find /usr/lib/python3*/dist-packages/certbot -maxdepth 2 -name ssl-dhparams.pem 2>/dev/null | head -1)
  if [ -n "$src" ]; then install -m 0644 "$src" /etc/letsencrypt/ssl-dhparams.pem; log "installed ssl-dhparams.pem"
  else warn "ssl-dhparams.pem not found in certbot package data"; fi
fi

# ── 6. Install full hardened config ───────────────────────────────────
if [ "$SKIP_FINAL" = "true" ]; then
  log "Leaving minimal HTTP-only config in place (per --skip-final-config)."
  log "Run again without that flag to switch to the hardened TLS config."
  exit 0
fi

# Switch sites: disable the minimal config, enable hardened.
rm -f /etc/nginx/sites-enabled/qleex-acme.conf
install -m 0644 "$QLEEX_DIR/deploy/nginx/qleex.conf.hardened" /etc/nginx/sites-available/qleex.conf
ln -sf /etc/nginx/sites-available/qleex.conf /etc/nginx/sites-enabled/qleex.conf

# Hardened config may include snippets — make sure they're in place.
# The hardened config includes them from /etc/nginx/qleex/snippets/ (see its
# header), so install there — NOT the default /etc/nginx/snippets/.
SNIPPETS_SRC="$QLEEX_DIR/deploy/nginx/snippets"
SNIPPETS_DST="/etc/nginx/qleex/snippets"
if [ -d "$SNIPPETS_SRC" ]; then
  install -d -o root -g root -m 0755 "$SNIPPETS_DST"
  for f in "$SNIPPETS_SRC"/*.conf; do
    [ -f "$f" ] || continue
    install -m 0644 "$f" "$SNIPPETS_DST/$(basename "$f")"
  done
  # http-level snippets MUST load at http {} top-level, not inside a server
  # block: rate-limit-zones.conf declares the limit_req_zone/limit_conn_zone the
  # hardened config references (auth/webhook/admin_api/general/conn_per_ip), and
  # slowloris.conf sets global timeouts (uses conn_per_ip, so it must load AFTER
  # zones — hence 00- before 01-). Drop them into conf.d, which nginx.conf
  # includes inside http {}. Without the zones, `nginx -t` fails with
  # "unknown limit_req zone".
  [ -f "$SNIPPETS_SRC/rate-limit-zones.conf" ] && install -m 0644 "$SNIPPETS_SRC/rate-limit-zones.conf" /etc/nginx/conf.d/00-qleex-zones.conf
  [ -f "$SNIPPETS_SRC/slowloris.conf" ] && install -m 0644 "$SNIPPETS_SRC/slowloris.conf" /etc/nginx/conf.d/01-qleex-slowloris.conf
  # Larger proxy header buffers — the Next.js CSP response header overflows the
  # nginx default (4k/8k) on the homepage/listing → 502. http-context.
  [ -f "$SNIPPETS_SRC/proxy-buffers.conf" ] && install -m 0644 "$SNIPPETS_SRC/proxy-buffers.conf" /etc/nginx/conf.d/02-qleex-proxy-buffers.conf
fi

if ! nginx -t; then
  warn "nginx -t failed on hardened config — reverting to minimal."
  rm -f /etc/nginx/sites-enabled/qleex.conf
  ln -sf "$MINIMAL_CONF" /etc/nginx/sites-enabled/qleex-acme.conf
  systemctl reload nginx
  exit 1
fi

systemctl reload nginx
log "✓ Hardened nginx config live with TLS."

# ── 7. Auto-renew sanity ──────────────────────────────────────────────
# Install a deploy-hook that reloads nginx after ANY successful renewal.
# The certbot package's certbot.timer/cron both run a bare `certbot -q
# renew` with no reload hook, so without this the renewed cert lands on
# disk while the running nginx keeps serving the OLD (expired) cert until
# a manual reload — a silent TLS outage ~90 days out. A deploy-hook in
# this dir runs for every renewed lineage regardless of the renew path.
install -d -m 0755 /etc/letsencrypt/renewal-hooks/deploy
cat > /etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh <<'HOOK'
#!/bin/sh
# Installed by cert-bootstrap.sh — reload nginx so it picks up renewed certs.
set -e
nginx -t && systemctl reload nginx
HOOK
chmod 0755 /etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh
log "✓ nginx-reload deploy-hook installed (renewed certs reload nginx automatically)."

if systemctl list-timers --all | grep -q certbot; then
  log "✓ certbot.timer present (auto-renewal active)."
else
  warn "certbot.timer not found — auto-renewal NOT scheduled."
  warn "Add a cron entry: 0 0,12 * * * certbot renew --quiet"
fi

log ""
log "Done. Smoke-test:"
for d in "${DOMAINS[@]}"; do
  log "  curl -sI https://$d | head -3"
done
