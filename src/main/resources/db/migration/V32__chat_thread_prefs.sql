-- M8 — per-user, per-thread inbox preferences: mute (suppress push), pin (sort to top),
-- archive (hide from the default list). One row per (thread, user); absence = all defaults off.

CREATE TABLE public.chat_thread_prefs (
    thread_id   uuid NOT NULL,
    user_id     uuid NOT NULL,
    muted       boolean DEFAULT false NOT NULL,
    pinned_at   timestamp with time zone,
    archived_at timestamp with time zone,
    updated_at  timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT chat_thread_prefs_pkey PRIMARY KEY (thread_id, user_id),
    CONSTRAINT chat_thread_prefs_thread_fk FOREIGN KEY (thread_id)
        REFERENCES public.booking_chat_threads(id) ON DELETE CASCADE,
    CONSTRAINT chat_thread_prefs_user_fk FOREIGN KEY (user_id)
        REFERENCES public.users(id) ON DELETE CASCADE
);

CREATE INDEX idx_chat_thread_prefs_user ON public.chat_thread_prefs (user_id);
