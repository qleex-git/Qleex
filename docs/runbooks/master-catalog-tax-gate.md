# Runbook — master catalog tax-visibility gate

## What this controls
Whether a master must have a **declared tax status** (НПД/ИП/ООО, not `NOT_SET`)
to appear in the public catalog. Single flag, read by **all three** public-catalog
gates so they never diverge:

- `MasterProfileRepository.searchMasters` — catalog **list** (`:requireTax` param)
- `MasterCatalogService.isMasterPubliclyVisible` — **detail / slots / slug** (used at the 404 checks)
- `SitemapService.masterEntries` — **SEO sitemap**

Source of truth: `MasterCatalogProperties.requireTaxDeclaration`
(prefix `app.masters.catalog`, default **false**).

## Flag

| Property | Env | Default |
|---|---|---|
| `app.masters.catalog.require-tax-declaration` | `APP_MASTERS_CATALOG_REQUIRE_TAX_DECLARATION` | `false` |

- **false** (offline-settlement era, NOW): masters are visible **without** a tax
  declaration. Tax was removed from onboarding — it returns when payments launch.
- **true** (payments era): a master must declare НПД/ИП/ООО to be public
  (ЗоЗПП ст.10 / 54-ФЗ — client must see the executor's tax form before booking).

**Deliberately NOT tied to `app.payments.enabled`.** Coupling them would make every
not-yet-declared master vanish from the catalog the instant payments flip ON — a
silent visibility cliff. This flag is flipped **separately, after a backfill**.

## Observability
Gauge `masters_public_catalog_count` (Micrometer/Prometheus) — active masters visible
under the current policy. Watch it across any flip; a sudden drop = masters lost visibility.

## Procedure: turning the gate ON (require tax) — at payments launch
Do NOT just flip it — it's a planned migration:
1. **Announce + backfill**: notify masters to declare their tax status; surface the
   tax step in onboarding/profile. Track declared-vs-total.
2. **Pre-check**: query how many active masters are still `NOT_SET`
   (`masters_public_catalog_count` with flag still false ≈ all active; compare to the
   declared count). Decide an acceptable cutover threshold.
3. **Flip**: set `APP_MASTERS_CATALOG_REQUIRE_TAX_DECLARATION=true` (Lockbox env) →
   restart backend.
4. **Verify**: `masters_public_catalog_count` drops to the declared-only count (expected,
   not a bug). Spot-check: a `NOT_SET` master 404s on detail AND is absent from
   `/public/masters` AND from the sitemap (list ⇔ detail ⇔ sitemap parity).

## Rollback
Set the env back to `false` + restart. Pure visibility toggle — **no data migration**,
fully reversible. NOT_SET masters reappear in list + detail + sitemap together.

## Tests
`SitemapServiceTest` (include when false / exclude when true), `com.qleex.masters.*`
(searchMasters threads `requireTax`; visibility predicate reads the flag). Run
`./gradlew test --tests "com.qleex.masters.*" --tests "com.qleex.seo.*"`.
