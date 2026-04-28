# module: pg

Yandex Managed PostgreSQL cluster, single-host, locked down to one app
security group. Generates the app user password and exports it as a
sensitive output.

## Usage

```hcl
module "pg" {
  source      = "../../modules/pg"
  environment = "prod"
  folder_id   = var.folder_id
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id
  zone        = module.vpc.subnet_zone

  app_security_group_id = module.vm.security_group_id
}

# Pipe the credentials into Lockbox:
module "app_env" {
  source = "../../modules/lockbox"
  # ...
  entries = {
    DATABASE_URL      = module.pg.connection_url
    DATABASE_PASSWORD = module.pg.database_password
  }
}
```

## Why pgbouncer (port 6432) not 5432

Yandex Managed PG fronts every cluster with pgbouncer. Backend should
always connect to 6432 — connection pooling is critical because the
default `max_connections` is low and our HikariCP pool would saturate
it without pgbouncer.

## Extensions

`btree_gist`, `pg_trgm`, `postgis` are pre-enabled at the database level.
`btree_gist` is required for the `EXCLUDE USING GIST` constraint that
prevents double-bookings (V3 migration). `pg_trgm` for fuzzy search
(masters catalog). `postgis` for geo queries (master coordinates).

## Backup / PITR

Backup window: 01:00-02:00 UTC. Retention: 7 days prod, 1 day staging.
PITR is automatic — restore via `yandex_mdb_postgresql_cluster_restore`
or the Yandex Console "Restore" button.

## Cost knob

`resource_preset_id` is the main cost lever. `s3-c2-m8` (2vCPU/8 GB) is
~5 500 ₽/month at 2026-04 prices. Burstable presets (`b3-c1-m4`) are
cheaper but throttle under sustained load.
