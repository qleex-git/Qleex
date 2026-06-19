-- M7 — master quick-reply templates (canned chat responses). Defaults are app-level; this
-- table holds each master's custom additions.

CREATE TABLE public.master_quick_replies (
    id             uuid DEFAULT gen_random_uuid() NOT NULL,
    master_user_id uuid NOT NULL,
    text           text NOT NULL,
    sort_order     integer DEFAULT 0 NOT NULL,
    created_at     timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT master_quick_replies_pkey PRIMARY KEY (id),
    CONSTRAINT master_quick_replies_text_check CHECK (length(text) >= 1 AND length(text) <= 1000),
    CONSTRAINT master_quick_replies_master_fk FOREIGN KEY (master_user_id)
        REFERENCES public.users(id) ON DELETE CASCADE
);

CREATE INDEX idx_master_quick_replies_master
    ON public.master_quick_replies (master_user_id, sort_order, created_at);
