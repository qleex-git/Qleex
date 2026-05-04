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

## Firewall ports binding (W12.D #9)

The SG attached to this VM is **default-deny on ingress** (Yandex SGs
treat ingress as an explicit allowlist). Only three ports are open:

| port | source              | purpose                                |
|------|---------------------|----------------------------------------|
| 22   | `admin_ssh_cidrs`   | SSH (override to office IPs in prod)   |
| 80   | `0.0.0.0/0`         | HTTP → 301 to HTTPS + Let's Encrypt http-01 |
| 443  | `0.0.0.0/0`         | HTTPS (nginx → backend/frontend)       |

Internal Docker services (backend `:8080`, frontend `:3000`,
prometheus `:9090`, grafana `:3001`, loki `:3100`, alertmanager
`:9093`, pgadmin `:5050`) bind to **`127.0.0.1`** in
`docker-compose.prod.yml` and are reachable only via nginx upstreams
or a `ssh -L` tunnel — they have no public surface even if a SG rule
were misconfigured later. Two-line defence-in-depth: SG default-deny
plus localhost-only port binds.

Verify after `tofu apply`:

```sh
# SG rules — should show 22, 80, 443 only
yc vpc security-group get qleex-prod-vm-sg --format json \
  | jq '.rules[] | select(.direction=="INGRESS")'

# From the public internet — should fail
curl -m 5 -fsS http://<vm-ip>:8080/actuator/health  # connection refused
curl -m 5 -fsS http://<vm-ip>:9090                  # connection refused
```
