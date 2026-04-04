-- Link bookings to virtual salon masters (nullable: individual masters never set it)
ALTER TABLE bookings
    ADD COLUMN salon_master_id UUID REFERENCES salon_masters(id) ON DELETE SET NULL;

-- Partial index: most bookings will have NULL salon_master_id
CREATE INDEX idx_bookings_salon_master ON bookings(salon_master_id)
    WHERE salon_master_id IS NOT NULL;

-- Composite index for slot overlap checks by salon master
CREATE INDEX idx_bookings_salon_master_range ON bookings(salon_master_id, starts_at, ends_at)
    WHERE salon_master_id IS NOT NULL AND status != 'CANCELLED';
