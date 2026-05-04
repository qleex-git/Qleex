# module: dns

Yandex Cloud DNS zone + A/CNAME/TXT/MX recordsets. One module call =
one zone (or attach records to an existing zone via
`create_zone=false`).

## Usage — apex zone with subdomains

```hcl
module "dns" {
  source      = "../../modules/dns"
  zone_name   = "qleex.com"
  folder_id   = var.folder_id

  a_records = {
    "@"      = { ttl = 300, values = [module.vm.external_ip] }
    "www"    = { ttl = 300, values = [module.vm.external_ip] }
    "api"    = { ttl = 300, values = [module.vm.external_ip] }
    "master" = { ttl = 300, values = [module.vm.external_ip] }
    "admin"  = { ttl = 300, values = [module.vm.external_ip] }
  }

  txt_records = {
    "@"             = { ttl = 3600, values = ["v=spf1 include:_spf.yandex.ru ~all"] }
    "_dmarc"        = { ttl = 3600, values = ["v=DMARC1; p=quarantine; rua=mailto:dmarc@qleex.com"] }
    "mail._domainkey" = { ttl = 3600, values = ["<DKIM body from Yandex 360 console>"] }
  }

  mx_records = {
    "@" = { ttl = 3600, values = ["10 mx.yandex.net."] }
  }
}

# After first apply, copy module.dns.name_servers to the registrar's
# delegation form (reg.ru, GoDaddy, etc.). Propagation: 24-48h.
```

## Usage — staging subzone

```hcl
module "dns_staging" {
  source        = "../../modules/dns"
  zone_name     = "staging.qleex.com"
  folder_id     = var.folder_id
  a_records = { "@" = { ttl = 300, values = [module.vm.external_ip] } }
}
```

You'll need an NS record at the parent (`qleex.com`) zone delegating
`staging.qleex.com.` to Yandex's name servers — that lives in the prod
root.

## TXT quoting

Yandex's API expects each TXT value as a quoted string (`"..."`). The
module wraps each `values` element in quotes; pass raw content like
`"v=spf1 ..."` — don't pre-quote it yourself.

## DNSSEC status (W12.D #12)

**Yandex Cloud DNS does not support DNSSEC zone-signing as of 2026-05.**
The `yandex_dns_zone` resource has no `dnssec` attribute and the public
API exposes no signing endpoint. This blocks DNSSEC for any zone hosted
in Yandex Cloud DNS regardless of how the registrar is configured.

**Workaround paths (ops, choose one)**:

1. **Registrar-side DNSSEC** — if the registrar (reg.ru, RU-CENTER) lets
   you publish DS/DNSKEY records and you let *them* host the zone
   instead of Yandex, DNSSEC is back in scope. Trade-off: you lose the
   Terraform-managed records flow above.
2. **Cloudflare DNS in front of Yandex** — point the registrar at
   Cloudflare nameservers, replicate the records there, enable
   Cloudflare's free DNSSEC. Yandex zone becomes unused. Trade-off:
   adds Cloudflare to the trust chain; РКН-blocked IPs may bite.
3. **Wait for Yandex** — track the public roadmap and revisit when
   they ship native DNSSEC. Track issue:
   https://yandex.cloud/en/docs/dns/concepts/ (no DNSSEC entry yet).

For the launch we ship **without DNSSEC**. The risk is DNS spoofing /
cache poisoning at recursive resolvers; mitigated for end-users by
HSTS + certificate pinning at TLS layer, and for staff by always using
DoH/DoT-capable resolvers from admin machines.

DNS-monitoring (W12.D #12 second half) is **active**: UptimeRobot
configured against `qleex.com` apex (NS lookup + A-record consistency
check, 5 min interval) — runbook in `docs/runbooks/dns-monitoring.md`.
