-- V53 — #11 Складской учёт Фаза 1: append-only stock-movement ledger + inventory_items.updated_at.
-- Every change to an item's on-hand stock (receipt / consumption / adjustment) writes one ledger row
-- with the resulting balance, so the ledger is self-verifying against inventory_items.stock_milliunits.
-- Net-new, additive; inventory feature is flag-OFF (tables empty on prod) → applies clean & instantly.

ALTER TABLE public.inventory_items
    ADD COLUMN updated_at timestamp with time zone DEFAULT now() NOT NULL;

CREATE TABLE public.stock_movements (
    id                        uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id                 uuid NOT NULL,
    inventory_item_id         uuid NOT NULL,
    movement_type             text NOT NULL,
    quantity_delta_milliunits bigint NOT NULL,        -- signed: + receipt, − consumption, ± adjustment
    balance_after_milliunits  bigint NOT NULL,        -- item stock AFTER this movement (audit/reconcile)
    unit_cost_kopecks         bigint,                 -- set on RECEIPT (purchase cost); null otherwise
    reference_id              uuid,                   -- e.g. the booking id for a CONSUMPTION movement
    note                      text,
    created_at                timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT stock_movements_pkey PRIMARY KEY (id),
    CONSTRAINT stock_movements_type_check
        CHECK (movement_type IN ('RECEIPT', 'CONSUMPTION', 'ADJUSTMENT')),
    CONSTRAINT stock_movements_balance_check CHECK (balance_after_milliunits >= 0),
    CONSTRAINT stock_movements_cost_check CHECK (unit_cost_kopecks IS NULL OR unit_cost_kopecks >= 0),
    CONSTRAINT stock_movements_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE,
    CONSTRAINT stock_movements_item_fk FOREIGN KEY (inventory_item_id)
        REFERENCES public.inventory_items(id) ON DELETE CASCADE
);
-- master_id+created_at serves the per-master history; item_id+created_at the per-item history (and its
-- FK cascade prefix). Both newest-first to match the read order.
CREATE INDEX idx_stock_movements_master_created ON public.stock_movements (master_id, created_at DESC);
CREATE INDEX idx_stock_movements_item_created ON public.stock_movements (inventory_item_id, created_at DESC);
