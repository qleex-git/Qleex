-- Phase 3a — dual-control for high-privilege role grants.
--
-- When app.auth.staff.dual-control-required is ON, granting ADMIN or SUPER_ADMIN
-- no longer applies immediately: it creates a PENDING request here, which a
-- DIFFERENT SUPER_ADMIN must approve (two-operator rule, mirrors V56 email-campaign
-- approval). Approval re-validates target + applies the role in one tx. Requests
-- expire (expires_at) and are swept by StaffAccessExpiryScheduler. SUPPORT grants
-- and demotions stay single-step (not routed here).
--
-- Additive: no existing behaviour changes while the flag is off (no rows created).

CREATE TABLE staff_role_grant_requests (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    target_user_id        UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requested_role        TEXT NOT NULL,
    requested_by_user_id  UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    approved_by_user_id   UUID REFERENCES users(id) ON DELETE SET NULL,
    status                TEXT NOT NULL DEFAULT 'PENDING',
    reason                TEXT NOT NULL,
    resolution_notes      TEXT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at            TIMESTAMPTZ NOT NULL,
    resolved_at           TIMESTAMPTZ,
    -- Only high-privilege grants are dual-controlled.
    CONSTRAINT srgr_requested_role_check
        CHECK (requested_role = ANY (ARRAY['ADMIN'::text, 'SUPER_ADMIN'::text])),
    CONSTRAINT srgr_status_check
        CHECK (status = ANY (ARRAY['PENDING'::text, 'APPROVED'::text, 'REJECTED'::text, 'EXPIRED'::text]))
);

-- At most ONE pending request per target (partial unique) — a second grant attempt
-- while one is open is rejected at the DB level, not just the service.
CREATE UNIQUE INDEX ux_srgr_one_pending_per_target
    ON staff_role_grant_requests (target_user_id) WHERE status = 'PENDING';

-- Queue listing (pending first, newest first) + the expiry sweep both scan by status.
CREATE INDEX idx_srgr_status_created ON staff_role_grant_requests (status, created_at);
-- FK-support indexes (V73 convention — avoid seq-scans on cascade / joins).
CREATE INDEX idx_srgr_requested_by ON staff_role_grant_requests (requested_by_user_id);
CREATE INDEX idx_srgr_approved_by ON staff_role_grant_requests (approved_by_user_id);
