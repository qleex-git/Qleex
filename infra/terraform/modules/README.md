# Qleex Terraform Modules

Reusable building blocks for the prod and staging environments. Each
module is self-contained — its own `versions.tf` + `README.md` with a
copy-paste usage example.

## Module catalogue

| module    | what it creates                                         | used by         |
|-----------|---------------------------------------------------------|-----------------|
| `vpc`     | VPC network + one subnet                                | every env       |
| `s3`      | Object Storage bucket + dedicated SA + static keys      | media, tfstate  |
| `lockbox` | KMS key + Lockbox secret with versioned entries         | env-secret bundles |
| `pg`      | Managed PostgreSQL cluster + DB + user + SG             | every env       |
| `redis`   | Managed Redis cluster + AUTH + SG                       | every env       |
| `vm`      | Compute Instance + SA + IAM roles + boot disk + SG      | every env       |
| `dns`     | Cloud DNS zone (optional) + A/CNAME/TXT/MX recordsets   | prod (apex), staging (subzone) |

## Composition order

```
vpc → vm → pg, redis  (pg/redis whitelist vm.security_group_id)
        ↘
         lockbox  (entries reference vm.service_account_id for the read role)
        ↘
         s3       (independent; outputs feed lockbox entries)
        ↘
         dns      (records reference vm.external_ip)
```

## Conventions

- Every module accepts `environment` (prod|staging) — drives both naming
  (`qleex-${environment}-...`) and behaviour (e.g. backup retention,
  cluster environment class PRESTABLE/PRODUCTION).
- Cross-module wiring is by ID/output, never by hardcoded names.
- Sensitive outputs (DB passwords, S3 keys, Redis AUTH) are marked
  `sensitive = true`. They never appear in plan output and should be
  piped straight into Lockbox.
- Each module owns its own security group. Cross-cutting allows
  (`pg.allow(vm.sg)`) are wired by the consumer module via
  `app_security_group_id` input.
- Resource labels: `{ environment, managed_by = "opentofu" }` on every
  taggable resource. Use the env root's `local.labels` to thread these.
- `lifecycle { prevent_destroy }` is **off** by default but flagged in
  `pg/main.tf` — flip it on after first prod apply to prevent
  `tofu destroy` from nuking the production database.

## Roadmap notes

- Multi-AZ: `vpc` currently creates one subnet. Adding a second subnet
  in a different zone is the path to multi-AZ PG/Redis (Yandex Managed
  services support up to 3-zone HA out of the box).
- Container Registry: not modelled here yet. Add when CI starts pushing
  images (W6.5).
- ALB / load balancer: not needed for Single-VM MVP. Add when scaling
  out to 2+ VMs.
