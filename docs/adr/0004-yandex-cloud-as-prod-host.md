# 0004. Yandex Cloud as primary prod host

Date: 2026-04-01
Status: Accepted

## Context

Qleex is a Russian-market product (RU mobile masters and clients, RU phone
auth, T-Bank acquiring, OFD fiscalization, 152-ФЗ data residency). The
hosting choice has both legal and operational dimensions.

- AWS / GCP / Azure: data-residency law (152-ФЗ) requires personal data of
  Russian citizens to live on a server physically in Russia. None of the
  Western hyperscalers operate AZ-shaped regions in Russia in 2026.
- Selectel / VK Cloud: viable Russian providers but smaller managed-service
  catalogues; Selectel doesn't have a managed Postgres tier comparable to
  Yandex MDB.
- Yandex Cloud: full managed PG / Redis / S3 / Lockbox / DNS / CDN / KMS
  surface; same provider as our DNS already.

## Decision

Yandex Cloud is the primary prod host. IaC via OpenTofu + the
`yandex-cloud/yandex` provider (~> 0.135). State stored in YOS bucket
`qleex-prod-tfstate` with versioning + Lockbox-managed deployer keys.

Modules (W6.2): `vpc`, `s3`, `lockbox`, `pg`, `redis`, `vm`, `dns`. Each
self-contained with its own SG, sensitive outputs, validation.

## Consequences

**Easier:**
- Data residency compliance is built-in — every resource lives in a Russian
  AZ.
- T-Bank webhooks reach the API in <50ms p95 — same datacentre.
- Yandex Lockbox for secrets means we never bake `JWT_SECRET` into images.

**Harder:**
- Less third-party tooling than AWS — no Tofu Cloud, fewer Terraform
  modules upstream. We write our own.
- Yandex SDK + IAM model is its own thing — engineers have to learn it.

**Traded off:**
- Vendor lock-in is real. Migration to another provider would mean rewriting
  IaC and rotating every secret. We accept this for the legal and latency
  benefits.

## Future

A second region for DR (cross-region read replica + S3 cross-region
replication) is in `I50-3` post-launch roadmap. Not started.
