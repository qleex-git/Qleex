# Disaster recovery

**Severity default**: SEV1 (full prod loss — DB destroyed, VM corrupted, account compromised)
**Owner**: ops on-call + leadership awareness
**RTO target**: 1 hour
**RPO target**: 5 minutes (PITR window)

This is the procedure for rebuilding production from cold backups when the live environment is unrecoverable.

## When to invoke

- Yandex Cloud account compromise (security incident)
- Managed PostgreSQL cluster destroyed and PITR window exhausted
- Deliberate data loss (e.g. dropped table without backup confirmation)
- Region-wide YC outage exceeding planned RTO

NOT for:
- Single-VM crash → just bounce VM (`I16` runbook)
- Recoverable PG issues → `database-down.md`
- Bad deploy → `deploy-rollback.md`

## Pre-flight: verify backups are intact (do this BEFORE you need them)

Quarterly ritual:
```sh
bash deploy/scripts/check-backup-freshness.sh
# Latest cold backup must be < 25h old
# Latest YC managed backup must be present (PITR window)
# S3 bucket `qleex-cold-backups` retention policy intact
```

## Recovery playbook

### Phase 1 — Triage (0-10 min)

1. **Confirm scope of loss**: what's destroyed?
   - PG only → restore PG, keep VM/S3
   - VM only → re-provision VM via Terraform, attach to existing PG
   - Full account → register new YC folder OR move to backup provider (Selectel)
2. **Status page**: declare full outage with ETR 1 hour.
3. **Engage YC support**: open priority ticket if their infra failed.
4. **Notify leadership** before announcing public ETA.

### Phase 2 — Rebuild infrastructure (10-30 min)

Assumes Terraform state and Lockbox secrets survived (they're in separate buckets/folders). If those are also lost, see "Worst-case: bare-metal restore" below.

1. **Apply Terraform from clean state**:
   ```sh
   cd infra/terraform/environments/prod
   tofu init
   tofu apply -auto-approve
   # ~15 min for VPC + VM + Managed PG + Redis + S3 to come up
   ```

2. **Restore Postgres**:

   Option A (preferred — within PITR window):
   ```sh
   # YC console → Managed PG → Backups → Latest backup → Restore
   # Or CLI:
   yc managed-postgresql cluster restore \
     --backup-id <latest-backup-id> \
     --name qleex-prod-pg \
     --recovery-target-time "$(date -u -d '5 minutes ago' +%FT%TZ)"
   ```

   Option B (PITR window exhausted — use cold backup created by `backup-cold.sh`):
   ```sh
   # The bucket contains: pg/qleex-<TS>.dump.zst.gpg (one per weekly run)
   # plus pg/latest-pointer.txt (text file, single line = key of newest dump).

   ENDPOINT=https://storage.yandexcloud.net
   BUCKET=qleex-cold-backups
   export AWS_ACCESS_KEY_ID="$COLD_BACKUP_S3_ACCESS_KEY"
   export AWS_SECRET_ACCESS_KEY="$COLD_BACKUP_S3_SECRET_KEY"

   # 1. Resolve latest key
   LATEST=$(aws --endpoint-url=$ENDPOINT s3 cp s3://$BUCKET/pg/latest-pointer.txt - | tr -d '\r\n')
   echo "Restoring from: $LATEST"

   # 2. Download
   aws --endpoint-url=$ENDPOINT s3 cp s3://$BUCKET/$LATEST /tmp/restore.dump.zst.gpg

   # 3. GPG-decrypt (requires the ops private key in local keyring)
   gpg --decrypt /tmp/restore.dump.zst.gpg > /tmp/restore.dump.zst

   # 4. Decompress
   zstd -d /tmp/restore.dump.zst -o /tmp/restore.dump

   # 5. pg_restore (custom format from `pg_dump -F c`)
   pg_restore -h <new-pg-host> -U qleex -d qleex \
     --no-owner --no-privileges --clean --if-exists \
     /tmp/restore.dump

   # 6. Shred the cleartext intermediate (ANY operator on this host
   #    could read it from disk otherwise)
   shred -u /tmp/restore.dump /tmp/restore.dump.zst
   ```

3. **Verify audit chain integrity** (V25 hash chain):
   ```sh
   bash deploy/scripts/verify-audit-chain.sh
   # If chain breaks across restore → file as documented PITR-detection event
   # (the AuditChainHealthGauge.applicationReady detects this and writes audit metadata)
   ```

### Phase 3 — Restore application (30-50 min)

1. **Pull container images** (digest-pinned, supply-chain verified via Cosign in W4):
   ```sh
   bash deploy/scripts/fetch-secrets.sh > /etc/qleex/.env.prod
   docker compose -f docker-compose.prod.yml pull
   docker compose -f docker-compose.prod.yml up -d
   bash deploy/scripts/wait-health.sh
   ```

2. **Restore S3 media** (if media bucket was lost):
   - YC Object Storage versioning is OFF by default for media (cost). If versioning was on, restore from version markers.
   - Otherwise: media is lost; user-uploaded portfolio photos cannot be recovered. Document and notify affected masters.

3. **Re-issue T-Bank webhook URL** if domain changed:
   - T-Bank merchant cabinet → Notification URL → update.
   - Verify with test payment.

4. **DNS cutover**:
   - If apex IP changed: update A records in Cloudflare/registrar.
   - TTL was 300s pre-incident → propagation < 5 min globally.

### Phase 4 — Verify & resume (50-60 min)

1. `bash deploy/scripts/smoke-test.sh` end-to-end
2. Manual booking + payment + Telegram notification round-trip
3. Audit chain head matches last sealed S3 head (`AuditHashSealScheduler` will reconcile)
4. Outbox processes any backlog (capped retry limit prevents runaway)
5. Grafana dashboards show traffic returning to baseline
6. Status page → `Resolved`

## Worst-case: bare-metal restore (Terraform state + Lockbox both lost)

Time-to-recovery: 4-8 hours.

1. Manual rebuild via YC console (follow `I16` runbook step by step)
2. Re-generate all secrets:
   ```sh
   openssl rand -base64 48  # JWT_SECRET
   openssl rand -base64 32  # OTP_PEPPER
   ```
   This **invalidates all sessions** — every user re-authenticates.
3. Re-issue T-Bank credentials via merchant cabinet
4. Re-issue Telegram bot tokens via BotFather (or rotate if compromised)
5. Restore PG from cold backup (above)
6. Re-deploy application
7. Communicate to users — extended downtime + session re-login

## Drill schedule

**Quarterly (W1 of Jan/Apr/Jul/Oct)**: practice Phase 1+2 against staging.
- Spin up new staging-DR cluster from cold backup
- Time the restore
- Document RTO actuals vs target
- File postmortem for any gap > 25% of target

**Annually**: full Phase 1-4 dry-run with leadership presence.

## Postmortem

ALWAYS file. Disaster recovery events are highest-stakes; the postmortem must capture:
- Root cause of original loss
- RTO and RPO actuals
- Did backups exist where expected? Were they readable?
- Communication: were users / leadership notified within target windows?
- Action items for next drill (always at least 1).
