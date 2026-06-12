-- V16 — add the missing actor FKs + indexes on the V15 trust tables (2026-06).
--
-- V15 indexed every NOT-NULL actor column but left the two nullable reviewer/lifter
-- columns (abuse_reports.reviewed_by, user_restrictions.lifted_by) as bare UUIDs — no
-- referential integrity, no index for "reports I reviewed" / "restrictions I lifted"
-- lookups. V15 is already applied (immutable), so this patches it additively.

ALTER TABLE abuse_reports
    ADD CONSTRAINT abuse_reports_reviewed_by_fk FOREIGN KEY (reviewed_by) REFERENCES users(id);
CREATE INDEX idx_abuse_reports_reviewed_by ON abuse_reports (reviewed_by);

ALTER TABLE user_restrictions
    ADD CONSTRAINT user_restrictions_lifted_by_fk FOREIGN KEY (lifted_by) REFERENCES users(id);
CREATE INDEX idx_user_restrictions_lifted_by ON user_restrictions (lifted_by);
