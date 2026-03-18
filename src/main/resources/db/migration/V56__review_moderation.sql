ALTER TABLE reviews
    ADD COLUMN moderation_status TEXT NOT NULL DEFAULT 'APPROVED'
        CHECK (moderation_status IN ('APPROVED', 'REJECTED', 'PENDING_REVIEW')),
    ADD COLUMN moderation_reason TEXT,
    ADD COLUMN moderated_by UUID REFERENCES users(id),
    ADD COLUMN moderated_at TIMESTAMPTZ;

CREATE INDEX idx_reviews_moderation_status ON reviews(moderation_status);
