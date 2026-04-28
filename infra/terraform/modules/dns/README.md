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
