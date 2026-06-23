-- V56 — #11 Складской учёт Фаза 1: suppliers/поставщики + RECEIPT movements can reference one.
-- Net-new, additive; inventory feature is flag-OFF (tables empty on prod) → applies clean & instantly.

CREATE TABLE public.suppliers (
    id         uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id  uuid NOT NULL,
    name       text NOT NULL,
    contact    text,
    note       text,
    is_active  boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT suppliers_pkey PRIMARY KEY (id),
    CONSTRAINT suppliers_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE
);
-- Active suppliers per master (the list query); also serves the FK cascade prefix.
CREATE INDEX idx_suppliers_master_active ON public.suppliers (master_id) WHERE is_active = true;
CREATE INDEX idx_suppliers_master ON public.suppliers (master_id);

-- Link a покупка (RECEIPT movement) to its supplier; SET NULL on supplier delete keeps the ledger row.
ALTER TABLE public.stock_movements ADD COLUMN supplier_id uuid;
ALTER TABLE public.stock_movements ADD CONSTRAINT stock_movements_supplier_fk
    FOREIGN KEY (supplier_id) REFERENCES public.suppliers(id) ON DELETE SET NULL;
CREATE INDEX idx_stock_movements_supplier_created
    ON public.stock_movements (supplier_id, created_at DESC) WHERE supplier_id IS NOT NULL;
