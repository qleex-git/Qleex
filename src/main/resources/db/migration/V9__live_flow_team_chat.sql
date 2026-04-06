-- Live client flow: arrival timestamp
ALTER TABLE bookings ADD COLUMN arrived_at TIMESTAMPTZ;
UPDATE bookings SET arrived_at = updated_at WHERE status = 'CLIENT_ARRIVED' AND arrived_at IS NULL;

-- Team chat
CREATE TABLE team_chat_threads (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  salon_id UUID NOT NULL REFERENCES salons(id) ON DELETE CASCADE,
  status TEXT NOT NULL DEFAULT 'OPEN',
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT uq_team_thread_salon UNIQUE (salon_id)
);

CREATE TABLE team_chat_messages (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  thread_id UUID NOT NULL REFERENCES team_chat_threads(id) ON DELETE CASCADE,
  sender_id UUID NOT NULL REFERENCES users(id),
  sender_name TEXT NOT NULL,
  sender_role TEXT NOT NULL DEFAULT 'MASTER',
  message TEXT NOT NULL,
  booking_ref_id UUID REFERENCES bookings(id),
  is_quick_action BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_tcm_thread_time ON team_chat_messages(thread_id, created_at);
