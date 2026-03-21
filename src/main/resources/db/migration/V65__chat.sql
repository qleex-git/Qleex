-- Thread: one per booking, lifecycle-bound
CREATE TABLE booking_chat_threads (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id  UUID NOT NULL UNIQUE REFERENCES bookings(id) ON DELETE CASCADE,
    status      TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    opened_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at   TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Messages: immutable, reference thread
CREATE TABLE chat_messages (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    thread_id           UUID NOT NULL REFERENCES booking_chat_threads(id) ON DELETE CASCADE,
    sender_id           UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_message_id   UUID,
    message_type        TEXT NOT NULL DEFAULT 'TEXT' CHECK (message_type IN ('TEXT', 'SYSTEM')),
    message             TEXT NOT NULL CHECK (length(message) BETWEEN 1 AND 1000),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (thread_id, client_message_id)
);
CREATE INDEX idx_chat_messages_thread ON chat_messages(thread_id, created_at, id);

-- Per-thread participant read cursor (replaces per-message read_at)
CREATE TABLE chat_read_cursors (
    thread_id    UUID NOT NULL REFERENCES booking_chat_threads(id) ON DELETE CASCADE,
    user_id      UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    last_read_at TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (thread_id, user_id)
);
