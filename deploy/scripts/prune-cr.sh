#!/usr/bin/env bash
#
# prune-cr.sh — prune old Yandex Container Registry images.
#
# Keeps the N newest TAGGED images per repo (current + previous, for rollback)
# AND every manifest created at-or-after the oldest kept tagged image — so the
# kept images' attestation/index manifests (pushed by buildx alongside each
# image) survive while older images + their attestations are removed.
#
# Why a separate script: deploy/scripts/prune.sh only prunes the VM's local
# docker images; it does NOT touch the registry, which otherwise grows without
# bound (96 images / ~50 GB before the first cleanup on 2026-06-10).
#
# Runs on the prod VM with NO yc CLI: it uses the instance-metadata service
# account IAM token + the CR REST API. The default SA has
# container-registry images.deleter (verified 2026-06-10 — a DELETE on a fake
# id returns 404 'not found', not 403).
#
# Cron (weekly, just after the docker prune):
#   30 3 * * 0 root /opt/qleex/deploy/scripts/prune-cr.sh >> /var/log/qleex-prune-cr.log 2>&1
#
# Env:
#   REGISTRY_ID  (default crp9jtd58o773bfq2no4)
#   KEEP         newest TAGGED images to retain per repo (default 2 = current+prev)
#   DRY_RUN=1    list what would be deleted, delete nothing
#
set -euo pipefail

REGISTRY_ID="${REGISTRY_ID:-crp9jtd58o773bfq2no4}"
KEEP="${KEEP:-2}"
DRY_RUN="${DRY_RUN:-0}"
API="https://container-registry.api.cloud.yandex.net/container-registry/v1"
META="http://169.254.169.254/computeMetadata/v1/instance/service-accounts/default/token"
TS="$(date -Is)"

TOK="$(curl -s -H 'Metadata-Flavor: Google' "$META" \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["access_token"])')"
[ -n "$TOK" ] || { echo "[$TS] prune-cr: ERROR no IAM token from metadata"; exit 1; }

echo "[$TS] prune-cr start (registry=$REGISTRY_ID keep=$KEEP tagged/repo dry_run=$DRY_RUN)"

# --- List all images (follow nextPageToken) ---
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
: > "$tmp/all.jsonl"
page=""
while :; do
  url="$API/images?registryId=$REGISTRY_ID&pageSize=1000"
  [ -n "$page" ] && url="$url&pageToken=$page"
  curl -s -H "Authorization: Bearer $TOK" "$url" -o "$tmp/page.json"
  python3 - "$tmp/page.json" >> "$tmp/all.jsonl" <<'PY'
import sys,json
d=json.load(open(sys.argv[1]))
for i in d.get('images',[]): print(json.dumps(i))
PY
  page="$(python3 -c 'import sys,json;print(json.load(open(sys.argv[1])).get("nextPageToken",""))' "$tmp/page.json")"
  [ -z "$page" ] && break
done

# --- Decide which ids to delete ---
# A "release" = an image whose tag is a 40-hex git SHA (what we push as the
# deploy tag). buildx ALSO pushes attestation/index manifests that carry a
# `sha256:...` referrer tag — those are NOT releases and must not be counted,
# else KEEP=2 would keep "current image + 1 attestation" and delete prev.
# Keep the KEEP newest releases; treat the oldest kept release's time minus a
# 1h slack as the cutoff so that release's own attestations (pushed ~1s before
# the image manifest) survive while genuinely old manifests + orphans are dropped.
python3 - "$KEEP" "$tmp/all.jsonl" > "$tmp/del.txt" <<'PY'
import sys,json,re
from datetime import datetime,timedelta
from collections import defaultdict
keep=int(sys.argv[1])
SHA=re.compile(r'^[0-9a-f]{40}$')
def ts(s): return datetime.fromisoformat(s.replace('Z','+00:00'))
imgs=[json.loads(l) for l in open(sys.argv[2]) if l.strip()]
g=defaultdict(list)
for i in imgs: g[i['name']].append(i)
for repo,arr in g.items():
    arr.sort(key=lambda x:x['createdAt'], reverse=True)
    releases=[x for x in arr if any(SHA.match(t) for t in (x.get('tags') or []))]
    if len(releases) <= keep:
        # Still drop orphan manifests older than the oldest release - 1h.
        if not releases: continue
        cutoff=ts(releases[-1]['createdAt'])-timedelta(hours=1)
    else:
        cutoff=ts(releases[keep-1]['createdAt'])-timedelta(hours=1)
    keep_ids={x['id'] for x in releases[:keep]}
    for x in arr:
        if x['id'] in keep_ids: continue       # never drop a kept release
        if ts(x['createdAt']) < cutoff:
            print(x['id'])
PY

COUNT="$(grep -c . "$tmp/del.txt" || true)"
echo "[$TS] prune-cr: $COUNT image(s) to delete"

if [ "$DRY_RUN" = "1" ]; then
  echo "[$TS] prune-cr: DRY_RUN — ids:"; cat "$tmp/del.txt"; exit 0
fi

ok=0; fail=0
while read -r id; do
  [ -z "$id" ] && continue
  code="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE -H "Authorization: Bearer $TOK" "$API/images/$id")"
  if [ "$code" = "200" ]; then ok=$((ok+1)); else echo "[$TS] prune-cr: delete $id → HTTP $code"; fail=$((fail+1)); fi
done < "$tmp/del.txt"

echo "[$TS] prune-cr done: deleted=$ok failed=$fail (kept $KEEP tagged/repo + their attestations)"
