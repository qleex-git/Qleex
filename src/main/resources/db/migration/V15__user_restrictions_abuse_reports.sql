-- V15 — trust & safety: user restriction history + user-submitted abuse reports (2026-06).
--
-- Restriction ENFORCEMENT already lives on users.status (BANNED/SUSPENDED + JwtAuthFilter);
-- these tables add the WHY/WHEN/WHO audit layer and a user-facing abuse-report queue. Additive,
-- enum-as-TEXT + CHECK, every FK indexed.

CREATE TABLE user_restrictions (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid NOT NULL,
    type        text NOT NULL,
    reason      text NOT NULL,
    created_by  uuid NOT NULL,
    created_at  timestamp with time zone NOT NULL DEFAULT now(),
    expires_at  timestamp with time zone,
    lifted_at   timestamp with time zone,
    lifted_by   uuid,
    CONSTRAINT user_restrictions_user_fk FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT user_restrictions_created_by_fk FOREIGN KEY (created_by) REFERENCES users(id),
    CONSTRAINT user_restrictions_type_check CHECK (type = ANY (ARRAY['BAN','SUSPEND']))
);
CREATE INDEX idx_user_restrictions_user ON user_restrictions (user_id, created_at DESC);
CREATE INDEX idx_user_restrictions_created_by ON user_restrictions (created_by);

CREATE TABLE abuse_reports (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id     uuid NOT NULL,
    target_user_id  uuid,
    target_type     text NOT NULL,
    context_id      uuid,
    reason          text NOT NULL,
    status          text NOT NULL DEFAULT 'OPEN',
    created_at      timestamp with time zone NOT NULL DEFAULT now(),
    reviewed_by     uuid,
    reviewed_at     timestamp with time zone,
    CONSTRAINT abuse_reports_reporter_fk FOREIGN KEY (reporter_id) REFERENCES users(id),
    CONSTRAINT abuse_reports_target_user_fk FOREIGN KEY (target_user_id) REFERENCES users(id),
    CONSTRAINT abuse_reports_target_type_check CHECK (target_type = ANY (ARRAY['USER','MASTER','BOOKING_CHAT','REVIEW'])),
    CONSTRAINT abuse_reports_status_check CHECK (status = ANY (ARRAY['OPEN','REVIEWED','ACTIONED','DISMISSED']))
);
CREATE INDEX idx_abuse_reports_reporter ON abuse_reports (reporter_id);
CREATE INDEX idx_abuse_reports_target_user ON abuse_reports (target_user_id);
CREATE INDEX idx_abuse_reports_status ON abuse_reports (status, created_at DESC);
