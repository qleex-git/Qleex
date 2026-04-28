# module: redis

Yandex Managed Redis cluster, single-host, AUTH-protected. Backs the
ResilientCacheErrorHandler cache layer (B3) and the Bucket4j rate-limit
filter (W2.B).

## Usage

```hcl
module "redis" {
  source      = "../../modules/redis"
  environment = "prod"
  folder_id   = var.folder_id
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id
  zone        = module.vpc.subnet_zone

  app_security_group_id = module.vm.security_group_id
  tls_enabled           = true   # prod only
  persistence_mode      = "ON"   # rate-limit needs durability
}
```

## persistence_mode: ON vs OFF

`ON` — Redis writes AOF to local disk. Token buckets survive restart, so
rate limits aren't reset by a Redis bounce. We pay ~16 GB SSD per host.

`OFF` — pure cache mode, no disk. Cheaper, faster, but a restart resets
everything. OK for staging.

## maxmemory_policy

`ALLKEYS_LRU` evicts the least recently used key when memory fills up.
Right choice for our mix — the cache is mostly read-heavy with hot keys
that should stay resident. If we ever store keys we can't lose (job
queues, distributed locks), switch to `VOLATILE_LRU` so only TTL'd keys
get evicted.

## TLS

Production uses 6380 (TLS). Staging defaults to 6379 (plain) so debugging
with `redis-cli` from the staging VM doesn't need cert wrangling.
