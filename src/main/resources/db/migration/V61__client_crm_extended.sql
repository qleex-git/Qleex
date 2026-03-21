ALTER TABLE client_notes
    ADD COLUMN birthday DATE,
    ADD COLUMN internal_rating SMALLINT CHECK (internal_rating IS NULL OR internal_rating BETWEEN 1 AND 5),
    ADD COLUMN referral_source TEXT CHECK (referral_source IS NULL OR char_length(referral_source) <= 100);

CREATE INDEX idx_bookings_master_client_status
    ON bookings(master_id, client_id, status, starts_at DESC);
CREATE INDEX idx_client_tag_assignments_master_tag
    ON client_tag_assignments(master_id, tag_id);
