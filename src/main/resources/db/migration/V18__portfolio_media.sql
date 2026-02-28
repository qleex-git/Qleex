-- I12: Media upload support
-- Add S3 storage key and processed variants to portfolio photos
-- Moderation: auto-APPROVED, admin can set REJECTED

ALTER TABLE master_portfolio_photos
    ADD COLUMN storage_key     TEXT,
    ADD COLUMN thumbnail_url   TEXT,
    ADD COLUMN medium_url      TEXT,
    ADD COLUMN moderation_status TEXT NOT NULL DEFAULT 'APPROVED';

ALTER TABLE master_portfolio_photos
    ADD CONSTRAINT chk_portfolio_moderation_status
        CHECK (moderation_status IN ('APPROVED', 'REJECTED'));

-- Partial index: quickly find rejected photos for admin moderation queue
CREATE INDEX idx_portfolio_photos_rejected
    ON master_portfolio_photos (master_id)
    WHERE moderation_status = 'REJECTED';
