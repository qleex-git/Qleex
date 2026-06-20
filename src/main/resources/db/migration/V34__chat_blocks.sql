-- D — pair-level chat block (client↔master). Pair-level (not thread-level) so a new booking
-- can't be used to bypass the block. FK ON DELETE CASCADE → rows are reclaimed on 152-ФЗ erasure.

CREATE TABLE public.chat_blocks (
    blocker_id uuid NOT NULL,
    target_id  uuid NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chat_blocks_pkey PRIMARY KEY (blocker_id, target_id),
    CONSTRAINT chat_blocks_no_self CHECK (blocker_id <> target_id),
    CONSTRAINT chat_blocks_blocker_fk FOREIGN KEY (blocker_id) REFERENCES public.users(id) ON DELETE CASCADE,
    CONSTRAINT chat_blocks_target_fk  FOREIGN KEY (target_id)  REFERENCES public.users(id) ON DELETE CASCADE
);

-- Reverse lookup ("am I blocked by anyone") — the forward direction is served by the PK.
CREATE INDEX idx_chat_blocks_target ON public.chat_blocks (target_id);
