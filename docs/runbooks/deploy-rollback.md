# Deploy rollback

**Severity default**: SEV1 if regression caused user-visible outage; SEV2 for performance/cosmetic.
**Owner**: ops on-call OR release engineer

Use this when a freshly-deployed image broke production. Goal: restore the previous container image (and matching frontend) within 5 minutes.

## When to use

- New deploy correlates with a metric regression (Grafana, Sentry, healthchecks).
- Symptoms started within 10 min of `deploy.yml` workflow finishing.
- Quick fix-forward via hotfix is NOT faster than rollback.

If the bug is in a Flyway migration that was just applied, see "Migration rollback" section below — it's NOT just `docker tag previous`.

## First 5 minutes (rollback)

1. **Identify the previous image digest**:
   ```sh
   # SSH to VM
   docker images cr.yandex/<registry>/qleex-backend --format \
     'table {{.Repository}}:{{.Tag}}\t{{.CreatedAt}}\t{{.Digest}}' \
     | head -10
   ```
   Or from GitHub Actions deploy.yml run history — last successful deploy SHA.

2. **Run the rollback script**:
   ```sh
   bash deploy/scripts/rollback.sh <previous-sha>
   # Internally: docker compose -f docker-compose.prod.yml down
   #             docker tag <prev-image> cr.yandex/<reg>/qleex-backend:latest
   #             docker compose -f docker-compose.prod.yml up -d
   #             bash deploy/scripts/wait-health.sh
   ```

3. **Frontend rollback** (if frontend was also part of this release):
   ```sh
   bash deploy/scripts/rollback.sh --frontend <previous-sha>
   ```

4. **Verify health**:
   ```sh
   curl -fsS https://api.qleex.com/actuator/health
   curl -fsS https://qleex.com/healthz
   ```

5. **Status page update**:
   ```sh
   bash deploy/scripts/incident-post.sh \
     --severity sev1 \
     --title "Rolled back release X.Y.Z due to regression" \
     --description "Production restored to previous build at HH:MM. Investigating root cause; new deploy gated on fix."
   ```

## Diagnose (after rollback, calmly)

Question to answer: **what changed and why didn't CI catch it?**

| Class of regression | Investigation path |
|---|---|
| Backend logic regression | `git log <prev-sha>..<current-sha> -- src/main/kotlin` — diff Kotlin changes |
| Frontend layout/state regression | `git log <prev-sha>..<current-sha>` in `qleex-web` — focus on changed pages |
| Performance regression | Compare Grafana panels pre-/post-deploy — heap, CPU, query rate |
| Schema regression (slow migration) | Check `flyway_schema_history` last run duration; PG `pg_stat_statements` reset post-deploy |
| Config regression | Compare Lockbox `qleex-prod-app-env` versions (Lockbox keeps history) |
| Container image regression | Check Trivy scan output of new vs old image; verify digest pin |

## Migration rollback (DANGER)

Flyway does NOT support `migrate undo` in OSS edition. If a forward migration broke prod:

1. **Identify the bad migration**:
   ```sql
   SELECT version, description, success, execution_time
   FROM flyway_schema_history
   ORDER BY installed_rank DESC LIMIT 5;
   ```
2. **DO NOT manually revert** by editing `flyway_schema_history` and dropping columns. That breaks audit-chain integrity (V25) and the verifier will alert.
3. **Compose a forward-fix migration**: `V{n+1}__revert_<feature>.sql` that semantically undoes the bad change. For schema removals — re-add the column + re-fill defaults.
4. **For data corruption**: see `disaster-recovery.md` PITR procedure — restore the database to just before migration, replay clean writes from outbox if any.
5. **For audit-chain divergence after rollback**: see `audit-chain-failover.md` and `v25-rollback.md`.

## Fix-forward instead of rollback

Prefer fix-forward when:
- Bug is in a non-critical surface (admin panel, analytics)
- Forward fix is mechanical and < 30 min to ship
- Rollback would require a paired DB rollback (very risky)

Don't fix-forward when:
- Booking, payment, or auth path is broken — rollback to known-good immediately
- Investigation takes longer than rollback

## Verify

1. `actuator/health` UP
2. Smoke-test booking flow end-to-end (`deploy/scripts/smoke-test.sh`)
3. p95 returns to baseline within 10 min
4. No new Sentry errors of the rolled-back type for 30 min

## Postmortem

ALWAYS file. Cover:
- What was the regression?
- Why did CI / staging / Lighthouse / e2e not catch it?
- New test, new alert, or new gate to add?

Add the regression class to `docs/postmortems/` index for trend tracking.
