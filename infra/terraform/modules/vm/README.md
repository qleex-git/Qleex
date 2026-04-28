# module: vm

Single Compute VM running the full Docker Compose stack (backend +
frontend + nginx). Service account is wired with the three IAM roles
the VM needs: Lockbox payload reader, Monitoring writer, Logging writer.

## Usage

```hcl
module "vm" {
  source      = "../../modules/vm"
  environment = "prod"
  folder_id   = var.folder_id
  zone        = module.vpc.subnet_zone
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id

  ssh_public_key  = file("~/.ssh/qleex_deploy.pub")
  admin_ssh_cidrs = ["198.51.100.10/32", "203.0.113.0/24"]

  cpu_cores  = 4
  memory_gb  = 8
  disk_size_gb = 80

  cloud_init = file("${path.module}/../../cloud-init/bootstrap.yaml")
}
```

## Why no public PG/Redis access

The VM SG (`security_group_id` output) is referenced by the PG and Redis
modules' ingress rules — those services trust this SG, not the VM's IP.
This means you can replace the VM (new IP) without re-tightening DB SGs.

## cloud_init

Default is a no-op (`package_update: true`). The real bootstrap script
(install Docker + nginx + certbot, pull images from Yandex Container
Registry, fetch secrets via `yc lockbox payload get`) lives outside this
module and gets passed in via `cloud_init`. Keep it in
`infra/cloud-init/` so it's versioned with the IaC.

## Cost knobs

| knob              | prod default  | staging hint           |
|-------------------|---------------|------------------------|
| `cpu_cores`       | 4             | 2                      |
| `memory_gb`       | 8             | 4                      |
| `core_fraction`   | 100           | 50 (burstable, cheaper)|
| `preemptible`     | false         | true (free-tier-ish)   |

Burstable + preemptible staging cuts the bill by ~70%; only flip those
for prod if you've absorbed the SLO impact.

## SSH access

`admin_ssh_cidrs` defaults to `0.0.0.0/0` — that's a footgun for prod.
Override to office/VPN egress IPs in your `terraform.tfvars`. The
default is open only because closing it would break first-boot SSH from
a fresh laptop with no static IP.
