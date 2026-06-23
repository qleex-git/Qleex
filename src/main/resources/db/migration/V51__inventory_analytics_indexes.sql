-- V51 — #11 Складской учёт: covering/partial indexes for the read paths added with the
-- payment-independent income work. Net-new, additive; the inventory feature is flag-OFF
-- (app.inventory.enabled=false) so these tables are empty on prod → applies clean & instantly.
-- No CONCURRENTLY (Flyway runs the migration in one transaction; empty tables, so no lock pain).

-- Per-service COGS rollup: MasterSelfAnalyticsQueries.getServiceBreakdown runs
--   SELECT service_id, SUM(material_cost_kopecks) FROM material_consumptions
--   WHERE master_id = ? AND service_id IS NOT NULL AND consumed_at >= ? AND consumed_at < ?
--   GROUP BY service_id
-- The existing (master_id, consumed_at) index serves the dashboard total but forces a heap fetch for
-- service_id + cost here. This partial covering index answers the per-service rollup index-only.
CREATE INDEX idx_material_consumptions_master_service_cost
    ON public.material_consumptions (master_id, service_id, consumed_at)
    INCLUDE (material_cost_kopecks)
    WHERE service_id IS NOT NULL;

-- Active-items list (InventoryService.listItems): WHERE master_id = ? AND is_active = true ORDER BY name.
-- The existing (master_id) index re-filters is_active and sorts name in memory; this partial index serves
-- the filter + sort directly and is the leading-column index a future low-stock scan will use. The
-- non-partial idx_inventory_items_master is KEPT (it still serves the master_profiles ON DELETE CASCADE
-- scan, which must see inactive rows too).
CREATE INDEX idx_inventory_items_master_active_name
    ON public.inventory_items (master_id, name)
    WHERE is_active = true;
