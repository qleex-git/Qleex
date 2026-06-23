-- V60 — #11 Складской учёт Фаза 1: retail product sales + SALE movement type. A sale decrements stock
-- (a SALE stock_movements row) and records revenue here; that revenue is unioned into the master's
-- realized income alongside completed bookings. Net-new, additive; inventory feature is flag-OFF
-- (tables empty on prod) → applies instantly. The retail_sales table itself is always present so the
-- income query can sum it (it's empty until retail selling is enabled).

CREATE TABLE public.retail_sales (
    id                  uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id           uuid NOT NULL,
    inventory_item_id   uuid NOT NULL,
    quantity_milliunits bigint NOT NULL,
    unit_price_kopecks  bigint NOT NULL,
    total_kopecks       bigint NOT NULL,
    client_id           uuid,
    sold_at             timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT retail_sales_pkey PRIMARY KEY (id),
    CONSTRAINT retail_sales_qty_check CHECK (quantity_milliunits > 0),
    CONSTRAINT retail_sales_price_check CHECK (unit_price_kopecks >= 0),
    CONSTRAINT retail_sales_total_check CHECK (total_kopecks >= 0),
    CONSTRAINT retail_sales_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE,
    CONSTRAINT retail_sales_item_fk FOREIGN KEY (inventory_item_id)
        REFERENCES public.inventory_items(id) ON DELETE CASCADE
);
-- master_id+sold_at: income sum over a period + the sales history; item_id: FK cascade + per-item.
CREATE INDEX idx_retail_sales_master_sold ON public.retail_sales (master_id, sold_at DESC);
CREATE INDEX idx_retail_sales_item ON public.retail_sales (inventory_item_id);

-- Allow the SALE stock-movement type.
ALTER TABLE public.stock_movements DROP CONSTRAINT stock_movements_type_check;
ALTER TABLE public.stock_movements ADD CONSTRAINT stock_movements_type_check
    CHECK (movement_type IN ('RECEIPT', 'CONSUMPTION', 'ADJUSTMENT', 'SALE'));
