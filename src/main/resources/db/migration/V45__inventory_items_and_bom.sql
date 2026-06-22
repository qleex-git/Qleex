-- V45 — #11 Складской учёт (inventory) Инкр.1: материалы + Bill-of-Materials. Net-new, additive.
-- Money = kopecks BIGINT (Long); quantity = integer milliunits (1 unit = 1000 milliunits, like kopecks —
-- no float/BigDecimal). Prod DB is not yet bootstrapped → applies clean; tables empty so no lock concern.

-- Master's materials (consumables) with cost + on-hand stock.
CREATE TABLE public.inventory_items (
    id                             uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id                      uuid NOT NULL,
    name                           text NOT NULL,
    unit                           text NOT NULL,            -- display label: "мл" / "шт" / "г"
    unit_cost_kopecks              bigint DEFAULT 0 NOT NULL, -- cost per 1 unit (1000 milliunits)
    stock_milliunits               bigint DEFAULT 0 NOT NULL, -- current on-hand, 1 unit = 1000 milliunits
    low_stock_threshold_milliunits bigint,                    -- null = no low-stock alert
    is_active                      boolean DEFAULT true NOT NULL,
    version                        bigint DEFAULT 0 NOT NULL,  -- optimistic lock for concurrent stock decrement
    created_at                     timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT inventory_items_pkey PRIMARY KEY (id),
    CONSTRAINT inventory_items_name_check CHECK (length(name) >= 1 AND length(name) <= 100),
    CONSTRAINT inventory_items_unit_check CHECK (length(unit) >= 1 AND length(unit) <= 20),
    CONSTRAINT inventory_items_unit_cost_check CHECK (unit_cost_kopecks >= 0),
    CONSTRAINT inventory_items_stock_check CHECK (stock_milliunits >= 0),
    CONSTRAINT inventory_items_low_stock_check
        CHECK (low_stock_threshold_milliunits IS NULL OR low_stock_threshold_milliunits >= 0),
    CONSTRAINT inventory_items_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE
);
-- Full (non-partial) index: serves both the FK cascade scan (all rows on master delete) and the
-- master's active-items list (is_active filtered in-query). Partial would miss inactive rows on cascade.
CREATE INDEX idx_inventory_items_master ON public.inventory_items (master_id);

-- Bill-of-Materials: how much of each material a service consumes per render.
CREATE TABLE public.service_materials (
    id                  uuid DEFAULT gen_random_uuid() NOT NULL,
    service_id          uuid NOT NULL,
    inventory_item_id   uuid NOT NULL,
    quantity_milliunits bigint NOT NULL,
    created_at          timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT service_materials_pkey PRIMARY KEY (id),
    CONSTRAINT service_materials_qty_check CHECK (quantity_milliunits > 0),
    CONSTRAINT uq_service_materials_service_item UNIQUE (service_id, inventory_item_id),
    CONSTRAINT service_materials_service_fk FOREIGN KEY (service_id)
        REFERENCES public.master_services(id) ON DELETE CASCADE,
    CONSTRAINT service_materials_item_fk FOREIGN KEY (inventory_item_id)
        REFERENCES public.inventory_items(id) ON DELETE CASCADE
);
-- service_id FK is served by the prefix of uq_service_materials_service_item; only item_id needs its own.
CREATE INDEX idx_service_materials_item ON public.service_materials (inventory_item_id);
