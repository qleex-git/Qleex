-- Profile notes with optional alert
CREATE TABLE client_notes (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id  UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    client_id  UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    note       TEXT NOT NULL CHECK (char_length(note) <= 2000),
    alert      TEXT CHECK (alert IS NULL OR char_length(alert) <= 500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (master_id, client_id)
);
CREATE INDEX idx_client_notes_master ON client_notes(master_id);

-- Master-defined tag dictionary
CREATE TABLE master_tags (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id  UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    name       TEXT NOT NULL CHECK (char_length(name) <= 30),
    color      TEXT CHECK (color IS NULL OR color ~ '^#[0-9a-fA-F]{6}$'),
    sort_order INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (master_id, name)
);
CREATE INDEX idx_master_tags_master ON master_tags(master_id);

-- Client-tag assignments
CREATE TABLE client_tag_assignments (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id  UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    client_id  UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tag_id     UUID NOT NULL REFERENCES master_tags(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (master_id, client_id, tag_id)
);
CREATE INDEX idx_client_tag_assignments_master_client ON client_tag_assignments(master_id, client_id);

-- Appointment note (per-booking, master-private)
ALTER TABLE bookings ADD COLUMN master_note TEXT CHECK (master_note IS NULL OR char_length(master_note) <= 500);
