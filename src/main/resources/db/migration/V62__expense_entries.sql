-- V62 — #11 финмодуль: master expense entries (rent / расходники / обучение / реклама / налог / …).
-- Feeds the P&L (чистая прибыль = доход − материалы(COGS) − расходы). Net-new, additive; behind
-- app.finance.expenses.enabled (default OFF) → table empty on prod, applies instantly.

CREATE TABLE public.expense_entries (
    id             uuid DEFAULT gen_random_uuid() NOT NULL,
    master_id      uuid NOT NULL,
    category       text NOT NULL,
    amount_kopecks bigint NOT NULL,
    incurred_at    timestamp with time zone NOT NULL,
    note           text,
    created_at     timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT expense_entries_pkey PRIMARY KEY (id),
    CONSTRAINT expense_entries_category_check
        CHECK (category IN ('MATERIALS', 'RENT', 'EDUCATION', 'MARKETING', 'TAX', 'OTHER')),
    CONSTRAINT expense_entries_amount_check CHECK (amount_kopecks >= 0),
    CONSTRAINT expense_entries_note_length CHECK (note IS NULL OR char_length(note) <= 300),
    CONSTRAINT expense_entries_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE
);
-- master_id+incurred_at serves the period list/sum + the FK cascade prefix.
CREATE INDEX idx_expense_entries_master_incurred ON public.expense_entries (master_id, incurred_at DESC);
