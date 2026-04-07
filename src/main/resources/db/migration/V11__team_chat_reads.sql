-- Team chat read tracking (per user per thread)
CREATE TABLE team_chat_reads (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  thread_id UUID NOT NULL REFERENCES team_chat_threads(id) ON DELETE CASCADE,
  last_read_message_id UUID REFERENCES team_chat_messages(id),
  last_read_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT uq_chat_read_user_thread UNIQUE (user_id, thread_id)
);
