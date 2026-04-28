# module: vpc

Network foundation — one VPC + one subnet in a single zone.

Multi-AZ is deferred (see `infra-plan.md` I50-4 cross-region DR). Until
then we run single-AZ; adding a second subnet here is the migration path.

## Usage

```hcl
module "vpc" {
  source      = "../../modules/vpc"
  environment = "staging"
  zone        = "ru-central1-a"
  subnet_cidr = "10.20.0.0/24"
  labels      = { managed_by = "opentofu", environment = "staging" }
}
```

Outputs `network_id` + `subnet_id` are consumed by `vm`, `pg`, `redis`.
Security groups are owned by each consumer module so that perimeter
rules live next to the resource that needs them.
