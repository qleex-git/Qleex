-- V59 — #11 Складской учёт Фаза 1: reorder-point + expiry on inventory items, for the proactive
-- "needs attention" list (low-stock ∪ below-reorder ∪ expiring-soon). Net-new, additive; inventory
-- feature is flag-OFF (table empty on prod) → applies instantly.

ALTER TABLE public.inventory_items
    ADD COLUMN reorder_point_milliunits bigint,
    ADD COLUMN expires_at timestamp with time zone;

ALTER TABLE public.inventory_items
    ADD CONSTRAINT inventory_items_reorder_point_check
        CHECK (reorder_point_milliunits IS NULL OR reorder_point_milliunits >= 0);
